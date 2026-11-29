package com.__found.smart_library.domain.user.entity;

/** 회원가입 때 신청한 사서 권한의 처리 상태. 신청하지 않은 사용자는 null 이다. */
public enum LibrarianRequestStatus {
    PENDING,
    APPROVED,
    REJECTED
}
