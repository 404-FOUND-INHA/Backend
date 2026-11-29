package com.__found.smart_library.domain.evaluation.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.List;

/**
 * 저장하지 않은 기준으로 예상 후보 수를 계산하는 요청. 기준·가중치 규칙은 {@link EvaluationSettingsUpdateRequest} 와 같다.
 * sessionId 를 생략하면 종합 평가를 가장 최근에 실행한 회차로 계산한다.
 */
public record EvaluationPreviewRequest(
        @NotNull @DecimalMin("0.0") @DecimalMax("100.0") @Digits(integer = 3, fraction = 2) BigDecimal disposalThreshold,
        @NotEmpty List<@NotNull @Valid CriterionWeight> weights,
        Long sessionId
) {
}
