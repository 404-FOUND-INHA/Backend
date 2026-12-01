package com.__found.smart_library.domain.misplacement.repository;

/**
 * 회차의 오배치 관측 하나(자동 판정 MISPLACED 또는 사서 검토 결과 MISPLACED). relocated 는 유효한 이동 완료 조치가 있는가.
 * expectedShelfId 는 대상 도서의 현재 정상 배치 서가다.
 */
public record MisplacementTarget(Long observationId, Long bookId, Long detectedShelfId, Long expectedShelfId,
                                 boolean relocated) {
}
