package com.__found.smart_library.domain.evaluation.dto;

/**
 * 기준 변경의 예상 영향. 같은 회차의 같은 평가축 점수로 현재 활성 기준(current)과 요청한 기준(preview)을 각각 계산한다.
 * 종합 평가를 실행한 회차가 없으면 sessionId·sessionName·zone 이 null 이고 모든 수가 0 이다.
 */
public record EvaluationPreviewResponse(
        Long sessionId,
        String sessionName,
        String zone,
        int evaluatedBooks,
        Counts current,
        Counts preview
) {

    /** 판정별 도서 수. 합계는 evaluatedBooks 와 같다. */
    public record Counts(int disposalReview, int keep, int notEvaluable) {
        public static final Counts EMPTY = new Counts(0, 0, 0);
    }
}
