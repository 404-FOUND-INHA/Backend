package com.__found.smart_library.domain.missing.service;

import com.__found.smart_library.domain.audit.entity.AuditLog;
import com.__found.smart_library.domain.audit.repository.AuditLogRepository;
import com.__found.smart_library.domain.book.entity.Book;
import com.__found.smart_library.domain.book.entity.LifecycleStatus;
import com.__found.smart_library.domain.book.entity.LoanStatus;
import com.__found.smart_library.domain.book.repository.BookRepository;
import com.__found.smart_library.domain.missing.dto.MissingCandidateResponse;
import com.__found.smart_library.domain.missing.dto.MissingCandidateReviewRequest;
import com.__found.smart_library.domain.missing.entity.MissingCandidate;
import com.__found.smart_library.domain.missing.entity.MissingCandidateStatus;
import com.__found.smart_library.domain.missing.repository.CandidateItemRow;
import com.__found.smart_library.domain.missing.repository.MissingCandidateRepository;
import com.__found.smart_library.domain.scan.entity.ScanSession;
import com.__found.smart_library.domain.scan.repository.ScanSessionRepository;
import com.__found.smart_library.domain.scan.repository.ScanSessionShelfRepository;
import com.__found.smart_library.global.exception.BusinessException;
import com.__found.smart_library.global.exception.ErrorCode;
import com.__found.smart_library.global.response.PageResponse;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 소재불명 후보 조회와 현장 확인 결과 기록. 후보 생성은 회차 확정 시 {@link MissingCandidateGenerator} 가 한다.
 *
 * <p>FOUND(현장에서 찾아 정상 배치 서가에 둠)로 기록하면 같은 트랜잭션에서 도서도 바꾼다: 마지막 확인 서가를 정상 배치
 * 서가로 바꾸고, 소재불명(MISSING)이던 도서는 정상(NORMAL)으로 되돌린다. RESOLVED 는 사서가 다른 사유로 종결하는
 * 상태라 도서를 바꾸지 않는다. 도서를 바꾸는 것은 FOUND 로 처음 바뀔 때 한 번뿐이고(같은 결과를 다시 저장해도 도서는
 * 그대로), 다음 경우에는 409 로 막아 아무것도 저장하지 않는다.
 * <ul>
 *   <li>도서에 정상 배치 서가가 없다(MISSING_002).</li>
 *   <li>후보를 만든 뒤 도서의 정상 배치 서가가 바뀌었다(MISSING_003).</li>
 *   <li>제적·대출 중·분실 처리된 도서다(MISSING_004). 그 상태는 이 API 로 바꾸지 않는다.</li>
 *   <li>후보 회차 뒤에 확정된 다른 회차가 그 서가를 다시 점검했다(MISSING_005). 과거 회차의 조치가 최신 위치를
 *       덮어쓰지 않게 한다.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class MissingCandidateService {

    private static final int MAX_PAGE_SIZE = 100;

    private final MissingCandidateRepository candidateRepository;
    private final ScanSessionRepository scanSessionRepository;
    private final ScanSessionShelfRepository sessionShelfRepository;
    private final BookRepository bookRepository;
    private final AuditLogRepository auditLogRepository;
    private final Clock clock;

    /** 회차의 소재불명 후보 목록. 연속 미발견 횟수가 많은 순. status 가 null 이면 전체. */
    public PageResponse<MissingCandidateResponse> list(Long sessionId, MissingCandidateStatus status,
                                                       int page, int size) {
        if (!scanSessionRepository.existsById(sessionId)) {
            throw new BusinessException(ErrorCode.SCAN_SESSION_NOT_FOUND);
        }
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        if ((long) safePage * safeSize > Integer.MAX_VALUE) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "page 값이 너무 큽니다.");
        }
        Page<CandidateItemRow> rows = candidateRepository.findItems(
                sessionId, status, PageRequest.of(safePage, safeSize));
        return PageResponse.from(rows.map(MissingCandidateResponse::from));
    }

    /** 현장 확인 결과를 기록한다. 다시 기록하면 덮어쓰며, 상태나 메모가 바뀌었을 때만 이력을 남긴다. */
    @Transactional
    public MissingCandidateResponse record(Long candidateId, MissingCandidateReviewRequest request, Long userId,
                                           boolean librarian) {
        if (request.status() == MissingCandidateStatus.PENDING) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "확인 결과로 PENDING 을 기록할 수 없습니다.");
        }
        if (request.status() == MissingCandidateStatus.FOUND && !librarian) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "정상 배치 처리(FOUND)는 사서만 할 수 있습니다.");
        }
        MissingCandidate candidate = candidateRepository.findForUpdate(candidateId)
                .orElseThrow(() -> new BusinessException(ErrorCode.MISSING_CANDIDATE_NOT_FOUND));
        String note = request.note() == null || request.note().isBlank() ? null : request.note().strip();

        MissingCandidateStatus beforeStatus = candidate.getStatus();
        String beforeNote = candidate.getNote();
        if (request.status() == MissingCandidateStatus.FOUND && beforeStatus != MissingCandidateStatus.FOUND) {
            restoreBook(candidate, userId);
        }
        candidate.record(request.status(), note, userId, LocalDateTime.now(clock));

        Map<String, Object> before = new LinkedHashMap<>();
        Map<String, Object> after = new LinkedHashMap<>();
        if (beforeStatus != request.status()) {
            before.put("status", beforeStatus.name());
            after.put("status", request.status().name());
        }
        if (!Objects.equals(beforeNote, note)) {
            before.put("note", beforeNote);
            after.put("note", note);
        }
        if (!after.isEmpty()) {
            auditLogRepository.save(AuditLog.builder()
                    .actorId(userId)
                    .entityType(AuditLog.ENTITY_MISSING_CANDIDATE)
                    .entityId(candidate.getId())
                    .action(beforeStatus != request.status()
                            ? AuditLog.ACTION_STATUS_CHANGE : AuditLog.ACTION_UPDATE)
                    .beforeData(before)
                    .afterData(after)
                    .build());
        }
        bookRepository.flush();   // 도서 낙관적 락 충돌을 응답을 만들기 전에 드러낸다
        return candidateRepository.findItem(candidate.getId())
                .map(MissingCandidateResponse::from)
                .orElseThrow(() -> new BusinessException(ErrorCode.MISSING_CANDIDATE_NOT_FOUND));
    }

    /** FOUND 반영: 도서를 정상 배치 서가에 둔 것으로 바꾼다. 막아야 하는 경우는 예외로 끝내 후보 기록도 롤백한다. */
    private void restoreBook(MissingCandidate candidate, Long actorId) {
        Book book = bookRepository.findById(candidate.getBookId())
                .orElseThrow(() -> new BusinessException(ErrorCode.BOOK_NOT_FOUND));
        if (book.getExpectedShelf() == null) {
            throw new BusinessException(ErrorCode.MISSING_BOOK_NO_EXPECTED_SHELF);
        }
        if (book.getLifecycleStatus() == LifecycleStatus.DISPOSED
                || book.getLoanStatus() == LoanStatus.ON_LOAN || book.getLoanStatus() == LoanStatus.LOST) {
            throw new BusinessException(ErrorCode.MISSING_BOOK_NOT_RESTORABLE);
        }
        Long expectedShelfId = book.getExpectedShelf().getId();
        if (!Objects.equals(candidate.getExpectedShelfId(), expectedShelfId)) {
            throw new BusinessException(ErrorCode.MISSING_EXPECTED_SHELF_CHANGED);
        }
        ScanSession session = scanSessionRepository.findById(candidate.getScanSessionId())
                .orElseThrow(() -> new BusinessException(ErrorCode.SCAN_SESSION_NOT_FOUND));
        if (session.getFinalizedAt() != null && sessionShelfRepository.existsCompletedCheckAfter(
                expectedShelfId, session.getId(), session.getFinalizedAt())) {
            throw new BusinessException(ErrorCode.MISSING_CANDIDATE_OUTDATED);
        }

        Long beforeShelfId = book.getCurrentShelf() == null ? null : book.getCurrentShelf().getId();
        String beforeShelfCode = book.getCurrentShelf() == null ? null : book.getCurrentShelf().getShelfCode();
        LifecycleStatus beforeStatus = book.getLifecycleStatus();

        book.restoreToExpectedShelf();

        boolean shelfChanged = !Objects.equals(beforeShelfId, expectedShelfId);
        boolean statusChanged = beforeStatus != book.getLifecycleStatus();
        if (!shelfChanged && !statusChanged) {
            return;
        }
        // 회차 확정이 남기는 도서 이력과 같은 키: 바뀐 필드만 담는다.
        Map<String, Object> before = new LinkedHashMap<>();
        Map<String, Object> after = new LinkedHashMap<>();
        if (shelfChanged) {
            before.put("currentShelfId", beforeShelfId);
            before.put("currentShelfCode", beforeShelfCode);
            after.put("currentShelfId", expectedShelfId);
            after.put("currentShelfCode", book.getExpectedShelf().getShelfCode());
        }
        if (statusChanged) {
            before.put("lifecycleStatus", beforeStatus.name());
            after.put("lifecycleStatus", book.getLifecycleStatus().name());
        }
        auditLogRepository.save(AuditLog.builder()
                .actorId(actorId)
                .entityType(AuditLog.ENTITY_BOOK)
                .entityId(book.getId())
                .action(statusChanged ? AuditLog.ACTION_STATUS_CHANGE : AuditLog.ACTION_UPDATE)
                .beforeData(before)
                .afterData(after)
                .build());
    }
}
