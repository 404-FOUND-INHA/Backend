package com.__found.smart_library.domain.user.dto;

import jakarta.validation.constraints.NotNull;

/** 사서 권한 신청 처리: 승인 또는 반려. */
public record LibrarianRequestReviewRequest(@NotNull Decision decision) {

    public enum Decision {
        APPROVE,
        REJECT
    }
}
