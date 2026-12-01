package com.__found.smart_library.domain.misplacement.service;

import com.__found.smart_library.domain.audit.entity.AuditLog;
import com.__found.smart_library.domain.audit.repository.AuditLogRepository;
import com.__found.smart_library.domain.book.entity.Book;
import com.__found.smart_library.domain.book.repository.BookRepository;
import com.__found.smart_library.domain.misplacement.dto.MisplacementDecisionRequest;
import com.__found.smart_library.domain.misplacement.dto.MisplacementDecisionResponse;
import com.__found.smart_library.domain.misplacement.entity.MisplacementAction;
import com.__found.smart_library.domain.misplacement.entity.MisplacementDecision;
import com.__found.smart_library.domain.misplacement.entity.MisplacementInvalidReason;
import com.__found.smart_library.domain.misplacement.repository.MisplacementDecisionQueryRepository;
import com.__found.smart_library.domain.misplacement.repository.MisplacementDecisionRepository;
import com.__found.smart_library.domain.observation.entity.BookObservation;
import com.__found.smart_library.domain.observation.repository.BookObservationRepository;
import com.__found.smart_library.domain.review.entity.Review;
import com.__found.smart_library.domain.review.repository.ReviewRepository;
import com.__found.smart_library.domain.review.service.ReviewService;
import com.__found.smart_library.domain.scan.entity.ScanSession;
import com.__found.smart_library.domain.scan.entity.ScanSessionStatus;
import com.__found.smart_library.domain.scan.repository.ScanSessionRepository;
import com.__found.smart_library.global.exception.BusinessException;
import com.__found.smart_library.global.exception.ErrorCode;
import com.__found.smart_library.global.lock.PostgresAdvisoryLock;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 오배치 관측에 대한 사서 조치(1차 조치). 회차가 REVIEW 상태(Vision 결과 수신 후 ~ 확정 전)일 때만 저장할 수 있고,
 * 확정된 회차는 조회만 된다. 대상은 자동 분석이 MISPLACED 이거나 사서 검토 결과가 MISPLACED 인 관측이다.
 *
 * <p>조치는 기록만 하고 도서는 바꾸지 않는다. 유효한 이동 완료(RELOCATED) 도서는 회차 확정 때 정상 배치 서가로 반영된다
 * (ScanFinalizationService). 그래서 미확정 회차를 삭제하거나 검토를 바꿔도 실제 도서 위치는 바뀌지 않는다.
 *
 * <p>사서 검토의 도서·최종 상태가 바뀌거나 검토가 취소되면 그 관측의 조치를 무효로 표시한다(기록은 남는다). 같은 도서로
 * 되돌려도 자동으로 유효해지지 않으며, 사서가 다시 저장해야 한다. 검토 저장·확정과 같은 회차 락으로 직렬화한다.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class MisplacementDecisionService {

    private final MisplacementDecisionRepository decisionRepository;
    private final MisplacementDecisionQueryRepository queryRepository;
    private final ScanSessionRepository scanSessionRepository;
    private final BookObservationRepository observationRepository;
    private final ReviewRepository reviewRepository;
    private final BookRepository bookRepository;
    private final AuditLogRepository auditLogRepository;
    private final PostgresAdvisoryLock advisoryLock;
    private final Clock clock;

    /** 관측의 조치. 아직 조치하지 않았으면 null. 회차·관측이 없으면 404 이다. */
    public MisplacementDecisionResponse get(Long sessionId, Long observationId) {
        findSession(sessionId);
        findObservation(sessionId, observationId);
        return queryRepository.findByObservation(sessionId, observationId)
                .map(MisplacementDecisionResponse::from).orElse(null);
    }

    /** 회차의 조치 목록(무효 포함). shelfId 를 주면 그 서가에서 발견한 관측의 조치만. 발견 서가 코드, 관측 ID 순이다. */
    public List<MisplacementDecisionResponse> list(Long sessionId, Long shelfId) {
        findSession(sessionId);
        return queryRepository.findBySession(sessionId, shelfId).stream()
                .map(MisplacementDecisionResponse::from).toList();
    }

    /** 조치를 저장한다. 처음이면 만들고, 있으면 바꾼다(같은 내용이고 무효 표시가 없으면 그대로). */
    @Transactional
    public MisplacementDecisionResponse decide(Long sessionId, Long observationId,
                                               MisplacementDecisionRequest request, Long userId) {
        advisoryLock.lock(ReviewService.REVIEW_LOCK_NAMESPACE, String.valueOf(sessionId));
        ScanSession session = findSession(sessionId);
        BookObservation observation = findObservation(sessionId, observationId);
        if (session.getStatus() != ScanSessionStatus.REVIEW) {
            throw new BusinessException(ErrorCode.MISPLACEMENT_SESSION_NOT_OPEN);
        }
        Review review = reviewRepository.findByObservationId(observationId).orElse(null);
        Long bookId = MisplacementValidity.targetBookId(observation.getAnalysisStatus(), observation.getBookId(),
                review == null ? null : review.getFinalStatus(), review == null ? null : review.getFinalBookId());
        if (bookId == null || observation.getDetectedShelfId() == null) {
            throw new BusinessException(ErrorCode.MISPLACEMENT_NOT_TARGET);
        }
        Book book = bookRepository.findById(bookId)
                .orElseThrow(() -> new BusinessException(ErrorCode.BOOK_NOT_FOUND));
        Long expectedShelfId = book.getExpectedShelf() == null ? null : book.getExpectedShelf().getId();
        if (request.decision() == MisplacementAction.RELOCATED && expectedShelfId == null) {
            throw new BusinessException(ErrorCode.MISPLACEMENT_NO_EXPECTED_SHELF);
        }
        String memo = request.memo() == null || request.memo().isBlank() ? null : request.memo().trim();
        LocalDateTime now = LocalDateTime.now(clock);

        MisplacementDecision decision = decisionRepository.findByObservationId(observationId).orElse(null);
        if (decision == null) {
            decision = MisplacementDecision.create(observationId, sessionId, bookId, observation.getDetectedShelfId(),
                    request.decision(), memo, expectedShelfId, userId, now);
            try {
                decisionRepository.saveAndFlush(decision);
            } catch (DataIntegrityViolationException e) {
                throw new BusinessException(ErrorCode.CONCURRENT_UPDATE);
            }
            record(userId, decision.getId(), AuditLog.ACTION_CREATE, null, snapshot(decision));
        } else if (!decision.isSame(bookId, request.decision(), memo, expectedShelfId)) {
            Map<String, Object> before = snapshot(decision);
            decision.change(bookId, request.decision(), memo, expectedShelfId, userId, now);
            decisionRepository.flush();
            record(userId, decision.getId(), AuditLog.ACTION_UPDATE, before, snapshot(decision));
        }
        return response(decision);
    }

    /**
     * 사서 검토가 바뀌거나 취소되었을 때 그 관측의 조치를 무효로 표시한다. 호출하는 쪽(검토 저장·취소)의 트랜잭션과 회차 락
     * 안에서 실행한다. 조치가 없거나 이미 무효면 아무것도 하지 않는다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void invalidateForReview(Long observationId, MisplacementInvalidReason reason, Long actorId) {
        decisionRepository.findByObservationId(observationId).ifPresent(decision -> {
            Map<String, Object> before = snapshot(decision);
            if (decision.invalidate(reason, LocalDateTime.now(clock))) {
                decisionRepository.flush();
                record(actorId, decision.getId(), AuditLog.ACTION_UPDATE, before, snapshot(decision));
            }
        });
    }

    private ScanSession findSession(Long sessionId) {
        return scanSessionRepository.findById(sessionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SCAN_SESSION_NOT_FOUND));
    }

    private BookObservation findObservation(Long sessionId, Long observationId) {
        return observationRepository.findById(observationId)
                .filter(o -> o.getScanSessionId().equals(sessionId))
                .orElseThrow(() -> new BusinessException(ErrorCode.SCAN_OBSERVATION_NOT_FOUND));
    }

    private MisplacementDecisionResponse response(MisplacementDecision decision) {
        return queryRepository.findById(decision.getId()).map(MisplacementDecisionResponse::from).orElseThrow();
    }

    private static Map<String, Object> snapshot(MisplacementDecision d) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("observationId", d.getObservationId());
        map.put("bookId", d.getBookId());
        map.put("decision", d.getDecision().name());
        map.put("memo", d.getMemo());
        map.put("expectedShelfId", d.getExpectedShelfId());
        map.put("invalidatedReason", d.getInvalidatedReason() == null ? null : d.getInvalidatedReason().name());
        return map;
    }

    private void record(Long actorId, Long decisionId, String action, Map<String, Object> before,
                        Map<String, Object> after) {
        auditLogRepository.save(AuditLog.builder()
                .actorId(actorId)
                .entityType(AuditLog.ENTITY_MISPLACEMENT_DECISION)
                .entityId(decisionId)
                .action(action)
                .beforeData(before)
                .afterData(after)
                .build());
    }
}
