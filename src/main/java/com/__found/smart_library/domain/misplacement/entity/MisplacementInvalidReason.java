package com.__found.smart_library.domain.misplacement.entity;

/**
 * 오배치 조치가 유효하지 않은 이유. REVIEW_CHANGED·REVIEW_CANCELED 는 저장된 표시(misplacement_decision.invalidated_reason)이고,
 * 나머지는 조회할 때 현재 데이터와 비교해 계산한다.
 */
public enum MisplacementInvalidReason {
    /** 사서 검토 결과(도서·최종 상태)가 바뀌었다. 같은 도서로 되돌려도 다시 저장하기 전까지 무효다. */
    REVIEW_CHANGED,
    /** 사서 검토가 취소되었다. */
    REVIEW_CANCELED,
    /** 관측이 지금은 오배치가 아니다. */
    NOT_MISPLACED,
    /** 조치한 도서와 지금 오배치로 판정된 도서가 다르다. */
    BOOK_CHANGED,
    /** 조치할 때의 정상 배치 서가와 도서의 현재 정상 배치 서가가 다르다. */
    EXPECTED_SHELF_CHANGED,
    /** 이동 완료가 아닌 조치(FALSE_DETECTION·HOLD)다. 확정 조건에서 처리 완료로 보지 않는다. */
    NOT_RELOCATED
}
