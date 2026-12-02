package com.__found.smart_library.domain.missing.dto;

import com.__found.smart_library.domain.book.entity.LifecycleStatus;
import com.__found.smart_library.domain.missing.entity.MissingCandidateStatus;
import com.__found.smart_library.domain.missing.repository.CandidateItemRow;
import java.time.LocalDateTime;

public record MissingCandidateResponse(
        Long candidateId,
        Book book,
        Long expectedShelfId,
        String expectedShelfCode,
        int consecutiveMissingCount,
        MissingCandidateStatus status,
        Long reviewedBy,
        String reviewedByName,
        LocalDateTime reviewedAt,
        String note,
        LocalDateTime createdAt
) {

    /** 도서의 지금 상태. FOUND 로 정상 배치 처리하면 currentShelf 가 정상 배치 서가로 바뀌어 있다. */
    public record Book(Long bookId, String registrationNo, String title, String callNumber,
                       LifecycleStatus lifecycleStatus, Long currentShelfId, String currentShelfCode) {
    }

    public static MissingCandidateResponse from(CandidateItemRow r) {
        return new MissingCandidateResponse(
                r.candidateId(),
                new Book(r.bookId(), r.registrationNo(), r.title(), r.callNumber(),
                        r.lifecycleStatus(), r.currentShelfId(), r.currentShelfCode()),
                r.expectedShelfId(), r.expectedShelfCode(), r.consecutiveMissingCount(), r.status(),
                r.reviewedBy(), r.reviewedByName(), r.reviewedAt(), r.note(), r.createdAt());
    }
}
