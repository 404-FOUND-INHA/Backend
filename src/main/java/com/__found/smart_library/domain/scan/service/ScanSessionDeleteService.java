package com.__found.smart_library.domain.scan.service;

import com.__found.smart_library.domain.audit.entity.AuditLog;
import com.__found.smart_library.domain.audit.repository.AuditLogRepository;
import com.__found.smart_library.domain.review.service.ReviewService;
import com.__found.smart_library.domain.scan.entity.ScanSession;
import com.__found.smart_library.domain.scan.entity.ScanSessionStatus;
import com.__found.smart_library.domain.scan.repository.ScanSessionDeleteRepository;
import com.__found.smart_library.domain.scan.repository.ScanSessionDeleteRepository.DependentResults;
import com.__found.smart_library.domain.scan.repository.ScanSessionRepository;
import com.__found.smart_library.global.exception.BusinessException;
import com.__found.smart_library.global.exception.ErrorCode;
import com.__found.smart_library.global.lock.PostgresAdvisoryLock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 확정되지 않은(IN_PROGRESS·REVIEW) 장서점검 회차의 물리 삭제.
 *
 * <p><b>락 순서</b>: 자료실 락(40401, 회차 생성과 같은 키) → 회차 락(40403, 검토·확정·오손 기록과 같은 키) →
 * scan_session 행 FOR UPDATE(Vision 수신과 같은 락). 이 방향을 거꾸로 잡는 트랜잭션이 없어(생성=40401 만, 검토·확정·오손=
 * 40403 만, Vision=행 락 만) 교착이 생기지 않는다. 처음 읽은 상태는 신뢰하지 않고 락을 모두 잡은 뒤 다시 읽어 판단한다.
 *
 * <p>삭제 전체가 하나의 트랜잭션이며 어느 단계에서 예외가 나도 전부 롤백된다.
 */
@Service
@RequiredArgsConstructor
public class ScanSessionDeleteService {

    private final ScanSessionRepository scanSessionRepository;
    private final ScanSessionDeleteRepository deleteRepository;
    private final AuditLogRepository auditLogRepository;
    private final PostgresAdvisoryLock advisoryLock;
    private final ApplicationEventPublisher events;

    public record SessionDeleted(long sessionId) {}

    @Transactional
    public void delete(Long sessionId, Long actorId) {
        // 1~2. 자료실만 알아내고(엔티티는 올리지 않는다) 자료실 락을 잡는다. 회차가 없으면 락 없이 404.
        List<String> found = deleteRepository.findTargetArea(sessionId);
        if (found.isEmpty()) {
            throw new BusinessException(ErrorCode.SCAN_SESSION_NOT_FOUND);
        }
        String zone = found.get(0);
        if (zone != null) {
            advisoryLock.lock(ScanSessionService.SCAN_SESSION_CREATE_LOCK_NAMESPACE, zone);
        }
        // 3. 회차별 락, 4. 회차 행 락
        advisoryLock.lock(ReviewService.REVIEW_LOCK_NAMESPACE, String.valueOf(sessionId));
        ScanSession session = scanSessionRepository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SCAN_SESSION_NOT_FOUND));

        // 5. 락 이후의 최신 상태로 판단한다.
        if (session.getStatus() == ScanSessionStatus.COMPLETED) {
            throw new BusinessException(ErrorCode.SCAN_SESSION_NOT_DELETABLE);
        }
        // 6. 이상 데이터는 아무것도 바꾸기 전에 검사한다. 임의로 지우지 않고 거부한다.
        DependentResults dependent = deleteRepository.countDependentResults(sessionId);
        if (dependent.exists()) {
            throw new BusinessException(ErrorCode.SCAN_SESSION_HAS_DEPENDENT_RESULTS,
                    "소재불명 후보 " + dependent.missingCandidates() + "건, 평가 결과 " + dependent.evaluations()
                            + "건이 있어 삭제할 수 없습니다.");
        }

        // 7. 독립 데이터는 참조만 해제하고, 종속 데이터는 FK 자식부터 지운다.
        int conditionReports = deleteRepository.detachConditionReports(sessionId);
        int workTasks = deleteRepository.detachWorkTasks(sessionId);
        int misplacementDecisions = deleteRepository.deleteMisplacementDecisions(sessionId);
        int reviews = deleteRepository.deleteReviews(sessionId);
        int candidates = deleteRepository.deleteMatchCandidates(sessionId);
        int observations = deleteRepository.deleteObservations(sessionId);
        int assignees = deleteRepository.deleteAssignees(sessionId);
        int shelves = deleteRepository.deleteSessionShelves(sessionId);
        if (deleteRepository.deleteSession(sessionId) != 1) {
            throw new IllegalStateException("회차 " + sessionId + " 삭제 결과가 1건이 아닙니다.");
        }

        events.publishEvent(new SessionDeleted(sessionId));

        // 8. 삭제 이력. 기존 REVIEW 감사 로그는 지우지 않는다.
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("sessionName", session.getSessionName());
        before.put("status", session.getStatus().name());
        before.put("zone", zone);
        before.put("shelfCount", shelves);
        before.put("assigneeCount", assignees);
        before.put("observationCount", observations);
        before.put("candidateCount", candidates);
        before.put("reviewCount", reviews);
        before.put("misplacementDecisionCount", misplacementDecisions);
        before.put("detachedConditionReportCount", conditionReports);
        before.put("detachedWorkTaskCount", workTasks);
        auditLogRepository.save(AuditLog.builder()
                .actorId(actorId)
                .entityType(AuditLog.ENTITY_SCAN_SESSION)
                .entityId(sessionId)
                .action(AuditLog.ACTION_DELETE)
                .beforeData(before)
                .build());
    }
}
