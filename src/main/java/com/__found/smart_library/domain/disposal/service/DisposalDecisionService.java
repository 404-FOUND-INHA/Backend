package com.__found.smart_library.domain.disposal.service;

import com.__found.smart_library.domain.audit.entity.AuditLog;
import com.__found.smart_library.domain.audit.repository.AuditLogRepository;
import com.__found.smart_library.domain.disposal.dto.DisposalDecisionRequest;
import com.__found.smart_library.domain.disposal.dto.DisposalDecisionResponse;
import com.__found.smart_library.domain.disposal.entity.DisposalAction;
import com.__found.smart_library.domain.disposal.entity.DisposalDecision;
import com.__found.smart_library.domain.disposal.repository.DisposalDecisionQueryRepository;
import com.__found.smart_library.domain.disposal.repository.DisposalDecisionRepository;
import com.__found.smart_library.domain.evaluation.composite.CompositeEvaluationService;
import com.__found.smart_library.domain.evaluation.entity.BookEvaluation;
import com.__found.smart_library.domain.evaluation.entity.CandidateStatus;
import com.__found.smart_library.domain.evaluation.entity.EvaluationType;
import com.__found.smart_library.domain.evaluation.repository.BookEvaluationRepository;
import com.__found.smart_library.domain.evaluation.run.EvaluationRun;
import com.__found.smart_library.domain.evaluation.run.EvaluationRunRepository;
import com.__found.smart_library.domain.evaluation.run.EvaluationRunStatus;
import com.__found.smart_library.global.exception.BusinessException;
import com.__found.smart_library.global.exception.ErrorCode;
import com.__found.smart_library.global.lock.PostgresAdvisoryLock;
import com.__found.smart_library.global.response.PageResponse;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 폐기 검토 후보에 대한 사서 조치. 시스템은 후보를 제안만 하고, 폐기 여부는 사서가 이 조치로 정한다.
 * 조치는 도서의 상태(제적 등)를 바꾸지 않는다. 실제 제적 처리는 별도 업무다.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class DisposalDecisionService {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_OFFSET = Integer.MAX_VALUE;

    private final DisposalDecisionRepository decisionRepository;
    private final DisposalDecisionQueryRepository queryRepository;
    private final BookEvaluationRepository evaluationRepository;
    private final AuditLogRepository auditLogRepository;
    private final PostgresAdvisoryLock advisoryLock;
    private final EvaluationRunRepository evaluationRunRepository;
    private final EntityManager entityManager;
    private final Clock clock;

    public DisposalDecisionResponse current(Long evaluationId) {
        return queryRepository.findByEvaluationId(evaluationId).map(DisposalDecisionResponse::from).orElse(null);
    }

    /** 조치 목록. 생략한 조건은 전체, zone 은 회차의 자료실(공백이면 전체). 최근 조치 순이다. */
    public PageResponse<DisposalDecisionResponse> list(DisposalAction decision, String zone, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        if ((long) safePage * safeSize > MAX_OFFSET) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "page 값이 너무 큽니다.");
        }
        String zoneFilter = zone == null || zone.isBlank() ? null : zone.trim();
        long total = queryRepository.count(decision, zoneFilter);
        var content = queryRepository.find(decision, zoneFilter, safePage * safeSize, safeSize).stream()
                .map(DisposalDecisionResponse::from).toList();
        return new PageResponse<>(content, safePage, safeSize, total, (int) Math.ceil((double) total / safeSize));
    }

    /**
     * 조치를 저장한다. 처음이면 만들고, 있으면 바꾼다(같은 조치·메모면 그대로). 폐기 검토 후보(Backend 종합 평가의
     * DISPOSAL_REVIEW)에만 저장할 수 있다. 동시에 처음 저장하면 한 요청만 성공하고 나머지는 409 이다.
     *
     * <p>같은 회차의 종합 평가 재실행과는 종합 평가와 같은 회차 Advisory Lock 으로 직렬화한다. 락을 잡은 뒤 평가를
     * 다시 읽으므로, 종합 평가가 먼저 후보에서 빼고 커밋했다면 409(DISPOSAL_001)이고 조치·이력을 남기지 않는다.
     */
    @Transactional
    public DisposalDecisionResponse decide(Long evaluationId, DisposalDecisionRequest request, Long userId) {
        BookEvaluation evaluation = evaluationRepository.findById(evaluationId)
                .filter(e -> e.getEvaluationType() == EvaluationType.BACKEND)
                .orElseThrow(() -> new BusinessException(ErrorCode.EVALUATION_NOT_FOUND));
        if (evaluation.getScanSessionId() != null) {
            advisoryLock.lock(CompositeEvaluationService.COMPOSITE_LOCK_NAMESPACE,
                    String.valueOf(evaluation.getScanSessionId()));
            // 락을 기다리는 사이 종합 평가가 커밋한 후보 여부·점수를 읽는다.
            entityManager.refresh(evaluation);
            assertEvaluationCompleted(evaluation.getScanSessionId());
        }
        if (evaluation.getCandidateStatus() != CandidateStatus.DISPOSAL_REVIEW) {
            throw new BusinessException(ErrorCode.DISPOSAL_NOT_CANDIDATE);
        }
        String memo = request.memo() == null || request.memo().isBlank() ? null : request.memo().trim();
        LocalDateTime now = LocalDateTime.now(clock);

        DisposalDecision decision = decisionRepository.findByEvaluationId(evaluationId).orElse(null);
        if (decision == null) {
            decision = DisposalDecision.create(evaluationId, evaluation.getScanSessionId(), evaluation.getBookId(),
                    request.decision(), memo, evaluation.getFinalScore(), userId, now);
            try {
                decisionRepository.saveAndFlush(decision);
            } catch (DataIntegrityViolationException e) {
                throw new BusinessException(ErrorCode.CONCURRENT_UPDATE);
            }
            record(userId, decision.getId(), AuditLog.ACTION_CREATE, null, snapshot(decision));
        } else if (!decision.isSame(request.decision(), memo)) {
            Map<String, Object> before = snapshot(decision);
            decision.change(request.decision(), memo, evaluation.getFinalScore(), userId, now);
            decisionRepository.flush();
            record(userId, decision.getId(), AuditLog.ACTION_UPDATE, before, snapshot(decision));
        }
        return queryRepository.findById(decision.getId()).map(DisposalDecisionResponse::from).orElseThrow();
    }

    /**
     * 가치평가가 끝난 회차에서만 조치를 저장한다. 일부 실패·진행 중·실패 상태에서 조치를 저장한 뒤 평가를 다시 실행하면
     * 판정과 조치가 어긋나기 때문이다. 자동 평가 도입 이전에 평가를 마친 회차는 실행 이력이 없으므로 그대로 허용한다.
     */
    private void assertEvaluationCompleted(Long sessionId) {
        EvaluationRun latest = evaluationRunRepository.findFirstByScanSessionIdOrderByIdDesc(sessionId).orElse(null);
        if (latest != null && latest.getStatus() != EvaluationRunStatus.COMPLETED) {
            throw new BusinessException(ErrorCode.DISPOSAL_EVALUATION_NOT_COMPLETED);
        }
    }

    private static Map<String, Object> snapshot(DisposalDecision d) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("evaluationId", d.getEvaluationId());
        map.put("decision", d.getDecision().name());
        map.put("memo", d.getMemo());
        return map;
    }

    private void record(Long actorId, Long decisionId, String action, Map<String, Object> before,
                        Map<String, Object> after) {
        auditLogRepository.save(AuditLog.builder()
                .actorId(actorId)
                .entityType(AuditLog.ENTITY_DISPOSAL_DECISION)
                .entityId(decisionId)
                .action(action)
                .beforeData(before)
                .afterData(after)
                .build());
    }
}
