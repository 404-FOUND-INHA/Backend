package com.__found.smart_library.domain.misplacement.service;

import com.__found.smart_library.domain.audit.entity.AuditLog;
import com.__found.smart_library.domain.audit.repository.AuditLogRepository;
import com.__found.smart_library.domain.book.entity.Book;
import com.__found.smart_library.domain.book.repository.BookRepository;
import com.__found.smart_library.domain.misplacement.dto.MisplacementDecisionRequest;
import com.__found.smart_library.domain.misplacement.dto.MisplacementDecisionResponse;
import com.__found.smart_library.domain.misplacement.entity.MisplacementAction;
import com.__found.smart_library.domain.misplacement.entity.MisplacementDecision;
import com.__found.smart_library.domain.misplacement.repository.MisplacementDecisionQueryRepository;
import com.__found.smart_library.domain.misplacement.repository.MisplacementDecisionRepository;
import com.__found.smart_library.domain.observation.entity.BookObservation;
import com.__found.smart_library.domain.observation.entity.ObservationAnalysisStatus;
import com.__found.smart_library.domain.observation.repository.BookObservationRepository;
import com.__found.smart_library.domain.review.entity.Review;
import com.__found.smart_library.domain.review.entity.ReviewFinalStatus;
import com.__found.smart_library.domain.review.repository.ReviewRepository;
import com.__found.smart_library.domain.scan.entity.ScanSession;
import com.__found.smart_library.domain.scan.entity.ScanSessionStatus;
import com.__found.smart_library.domain.scan.repository.ScanSessionRepository;
import com.__found.smart_library.domain.shelf.entity.Shelf;
import com.__found.smart_library.domain.shelf.repository.ShelfRepository;
import com.__found.smart_library.global.exception.BusinessException;
import com.__found.smart_library.global.exception.ErrorCode;
import com.__found.smart_library.global.lock.PostgresAdvisoryLock;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 오배치 관측에 대한 사서 조치. 점검이 확정된(COMPLETED) 회차에서, 자동 분석이 오배치(MISPLACED)로 판정했거나 사서 검토
 * 결과가 오배치(MISPLACED)인 관측에만 저장할 수 있다. 확정 전 검토(review)와는 별개로 실제 서가 정리 결과를 남긴다.
 *
 * <p>도서 반영 규칙:
 * <ul>
 *   <li>RELOCATED(정상 배치 서가로 이동 완료): 도서의 현재 서가(current_shelf)를 정상 배치 서가로 바꾼다. 이미 정상 배치
 *       서가에 있으면 그대로 두고, 현재 서가가 발견 서가도 정상 배치 서가도 아니면(이후 점검에서 다른 곳에서 확인됨 등)
 *       어느 쪽이 맞는지 알 수 없어 409 로 막는다.</li>
 *   <li>FALSE_DETECTION·HOLD: 도서를 바꾸지 않는다. 이동 완료였던 조치를 이것으로 바꾸면, 옮긴 뒤 도서가 바뀌지 않았고
 *       같은 도서의 다른 이동 완료 조치가 없을 때만 옮기기 전 서가로 되돌린다.</li>
 * </ul>
 * 조치와 도서 변경은 audit_log 에 남긴다(도서 변경은 점검 확정과 같은 키). 같은 도서의 조치는 도서 단위 Advisory Lock 으로
 * 직렬화하고, 다른 회차 확정과의 경합은 도서의 낙관적 락(version)이 막는다.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class MisplacementDecisionService {

    /** 도서별 오배치 조치 직렬화용 Advisory Lock 네임스페이스. 다른 기능의 락 키와 겹치지 않게 고정값으로 쓴다. */
    public static final int MISPLACEMENT_LOCK_NAMESPACE = 40405;

    private final MisplacementDecisionRepository decisionRepository;
    private final MisplacementDecisionQueryRepository queryRepository;
    private final ScanSessionRepository scanSessionRepository;
    private final BookObservationRepository observationRepository;
    private final ReviewRepository reviewRepository;
    private final BookRepository bookRepository;
    private final ShelfRepository shelfRepository;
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

    /** 회차의 조치 목록. shelfId 를 주면 그 서가에서 발견한 관측의 조치만. 발견 서가 코드, 관측 ID 순이다. */
    public List<MisplacementDecisionResponse> list(Long sessionId, Long shelfId) {
        findSession(sessionId);
        return queryRepository.findBySession(sessionId, shelfId).stream()
                .map(MisplacementDecisionResponse::from).toList();
    }

    /** 조치를 저장한다. 처음이면 만들고, 있으면 바꾼다(같은 조치·메모면 그대로). */
    @Transactional
    public MisplacementDecisionResponse decide(Long sessionId, Long observationId,
                                               MisplacementDecisionRequest request, Long userId) {
        ScanSession session = findSession(sessionId);
        BookObservation observation = findObservation(sessionId, observationId);
        if (session.getStatus() != ScanSessionStatus.COMPLETED) {
            throw new BusinessException(ErrorCode.MISPLACEMENT_SESSION_NOT_COMPLETED);
        }
        Long bookId = misplacedBookId(observation);
        if (bookId == null || observation.getDetectedShelfId() == null) {
            throw new BusinessException(ErrorCode.MISPLACEMENT_NOT_TARGET);
        }
        advisoryLock.lock(MISPLACEMENT_LOCK_NAMESPACE, String.valueOf(bookId));

        String memo = request.memo() == null || request.memo().isBlank() ? null : request.memo().trim();
        MisplacementDecision decision = decisionRepository.findByObservationId(observationId).orElse(null);
        if (decision != null && decision.isSame(request.decision(), memo)) {
            return response(decision);
        }

        Book book = bookRepository.findById(bookId)
                .orElseThrow(() -> new BusinessException(ErrorCode.BOOK_NOT_FOUND));
        Long expectedShelfId = book.getExpectedShelf() == null ? null : book.getExpectedShelf().getId();
        Long detectedShelfId = observation.getDetectedShelfId();
        LocalDateTime now = LocalDateTime.now(clock);

        Map<String, Object> before = decision == null ? null : snapshot(decision);
        if (decision == null) {
            decision = MisplacementDecision.create(observationId, sessionId, bookId, detectedShelfId,
                    request.decision(), memo, expectedShelfId, userId, now);
        } else {
            decision.change(request.decision(), memo, expectedShelfId, userId, now);
        }

        if (request.decision() == MisplacementAction.RELOCATED) {
            relocate(book, decision, expectedShelfId, detectedShelfId, userId);
        } else {
            undoRelocation(book, decision, userId);
        }

        if (before == null) {
            try {
                decisionRepository.saveAndFlush(decision);
            } catch (DataIntegrityViolationException e) {
                throw new BusinessException(ErrorCode.CONCURRENT_UPDATE);
            }
            record(userId, decision.getId(), AuditLog.ACTION_CREATE, null, snapshot(decision));
        } else {
            decisionRepository.flush();
            record(userId, decision.getId(), AuditLog.ACTION_UPDATE, before, snapshot(decision));
        }
        bookRepository.flush();
        return response(decision);
    }

    /**
     * 이동 완료: 정상 배치 서가로 옮긴다. 이미 정상 배치 서가에 있으면 그대로 두며, 이전에 이 조치로 옮긴 기록도 유지한다.
     * 옮기면 실제 목적지와 옮긴 직후의 도서 version 을 기록해 두어 나중에 되돌릴 수 있는지 판단한다.
     */
    private void relocate(Book book, MisplacementDecision decision, Long expectedShelfId, Long detectedShelfId,
                          Long userId) {
        if (expectedShelfId == null) {
            throw new BusinessException(ErrorCode.MISPLACEMENT_NO_EXPECTED_SHELF);
        }
        Long currentShelfId = currentShelfId(book);
        if (Objects.equals(currentShelfId, expectedShelfId)) {
            return;
        }
        if (!Objects.equals(currentShelfId, detectedShelfId)) {
            throw new BusinessException(ErrorCode.MISPLACEMENT_LOCATION_CHANGED);
        }
        moveBook(book, expectedShelfId, userId);
        bookRepository.flush(); // version 을 올려 옮긴 직후 값을 읽는다.
        decision.recordMove(currentShelfId, expectedShelfId, book.getVersion());
    }

    /**
     * 이동 완료였던 조치를 바꾸면 옮기기 전 서가로 되돌린다. 단, 옮긴 뒤 도서가 한 번도 바뀌지 않았을 때만이다(version 비교).
     * 그 사이 다른 점검 확정이나 수정이 있었다면 위치가 같아 보여도 그 값이 더 최신이므로 되돌리지 않는다.
     * 같은 도서의 다른 관측(다른 회차)이 이동 완료로 남아 있으면, 그 조치가 정상 배치 서가에 있다는 근거이므로 되돌리지 않는다.
     */
    private void undoRelocation(Book book, MisplacementDecision decision, Long userId) {
        if (!decision.hasMove()) {
            return;
        }
        if (Objects.equals(book.getVersion(), decision.getMovedBookVersion())
                && Objects.equals(currentShelfId(book), decision.getMovedToShelfId())
                && !decisionRepository.existsByBookIdAndDecisionAndIdNot(
                        book.getId(), MisplacementAction.RELOCATED, decision.getId())) {
            moveBook(book, decision.getMovedFromShelfId(), userId);
        }
        decision.clearMove();
    }

    private void moveBook(Book book, Long shelfId, Long userId) {
        Shelf target = shelfRepository.findById(shelfId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SHELF_NOT_FOUND));
        Long beforeId = currentShelfId(book);
        String beforeCode = book.getCurrentShelf() == null ? null : book.getCurrentShelf().getShelfCode();
        book.moveTo(target);

        Map<String, Object> before = new LinkedHashMap<>();
        before.put("currentShelfId", beforeId);
        before.put("currentShelfCode", beforeCode);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("currentShelfId", target.getId());
        after.put("currentShelfCode", target.getShelfCode());
        auditLogRepository.save(AuditLog.builder()
                .actorId(userId)
                .entityType(AuditLog.ENTITY_BOOK)
                .entityId(book.getId())
                .action(AuditLog.ACTION_UPDATE)
                .beforeData(before)
                .afterData(after)
                .build());
    }

    /** 오배치 관측의 도서. 자동 분석이 오배치로 판정했으면 매칭 도서, 사서 검토가 오배치면 사서가 확정한 도서다. */
    private Long misplacedBookId(BookObservation observation) {
        if (observation.getAnalysisStatus() == ObservationAnalysisStatus.MISPLACED) {
            return observation.getBookId();
        }
        if (observation.getAnalysisStatus() == ObservationAnalysisStatus.REVIEW_REQUIRED) {
            return reviewRepository.findByObservationId(observation.getId())
                    .filter(r -> r.getFinalStatus() == ReviewFinalStatus.MISPLACED)
                    .map(Review::getFinalBookId)
                    .orElse(null);
        }
        return null;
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

    private static Long currentShelfId(Book book) {
        return book.getCurrentShelf() == null ? null : book.getCurrentShelf().getId();
    }

    private static Map<String, Object> snapshot(MisplacementDecision d) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("observationId", d.getObservationId());
        map.put("bookId", d.getBookId());
        map.put("decision", d.getDecision().name());
        map.put("memo", d.getMemo());
        map.put("expectedShelfId", d.getExpectedShelfId());
        map.put("movedFromShelfId", d.getMovedFromShelfId());
        map.put("movedToShelfId", d.getMovedToShelfId());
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
