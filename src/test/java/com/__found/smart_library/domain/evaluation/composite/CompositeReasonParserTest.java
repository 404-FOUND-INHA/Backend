package com.__found.smart_library.domain.evaluation.composite;

import static org.assertj.core.api.Assertions.assertThat;

import com.__found.smart_library.domain.evaluation.composite.CompositeReasonParser.Line;
import com.__found.smart_library.domain.evaluation.composite.CompositeScoreCalculator.AxisScore;
import com.__found.smart_library.domain.evaluation.entity.CriterionType;
import java.math.BigDecimal;
import java.util.EnumMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 선정 근거 문장 파서. 문장은 CompositeScoreCalculator 가 만들므로 실제 계산 결과로 형식이 맞는지 함께 검증한다. */
class CompositeReasonParserTest {

    private final CompositeScoreCalculator calculator = new CompositeScoreCalculator();

    private static Map<CriterionType, BigDecimal> weights(String demand, String rarity, String duplication,
                                                          String content, String physical) {
        Map<CriterionType, BigDecimal> map = new EnumMap<>(CriterionType.class);
        map.put(CriterionType.DEMAND, new BigDecimal(demand));
        map.put(CriterionType.RARITY, new BigDecimal(rarity));
        map.put(CriterionType.DUPLICATION, new BigDecimal(duplication));
        map.put(CriterionType.CONTENT_VALIDITY, new BigDecimal(content));
        map.put(CriterionType.PHYSICAL_CONDITION, new BigDecimal(physical));
        return map;
    }

    @Test
    @DisplayName("계산 결과 문장에서 기준 점수와 평가축별 점수·가중치·기여도·근거를 그대로 꺼낸다")
    void parsesCalculatorOutput() {
        Map<CriterionType, AxisScore> scores = new EnumMap<>(CriterionType.class);
        scores.put(CriterionType.DEMAND, new AxisScore(new BigDecimal("82"), "최근 3년 대출 0건, 마지막 대출일 없음 (누적 5건)"));
        scores.put(CriterionType.RARITY, new AxisScore(new BigDecimal("75"), "JEV 단계 3, 신뢰도 0.8200"));
        scores.put(CriterionType.DUPLICATION, new AxisScore(new BigDecimal("85"), "같은 청구기호의 도서 3권"));
        scores.put(CriterionType.CONTENT_VALIDITY, new AxisScore(new BigDecimal("68"), "JEV 단계 2"));
        scores.put(CriterionType.PHYSICAL_CONDITION, new AxisScore(new BigDecimal("10"), "오손 기록 없음"));

        var outcome = calculator.calculate(scores, weights("0.3500", "0.2500", "0.2000", "0.2000", "0"),
                new BigDecimal("60"), "v7");
        var parsed = CompositeReasonParser.parse(outcome.reason());

        assertThat(parsed.threshold()).isEqualByComparingTo("60");
        assertThat(parsed.lines()).hasSize(5);
        Line demand = parsed.lines().get(0);
        assertThat(demand.criterionType()).isEqualTo(CriterionType.DEMAND);
        assertThat(demand.score()).isEqualByComparingTo("82");
        assertThat(demand.weight()).isEqualByComparingTo("0.35");
        assertThat(demand.contribution()).isEqualByComparingTo("28.70");
        assertThat(demand.basis()).isEqualTo("최근 3년 대출 0건, 마지막 대출일 없음 (누적 5건)");
        Line content = parsed.lines().get(3);
        assertThat(content.criterionType()).isEqualTo(CriterionType.CONTENT_VALIDITY);
        assertThat(content.weight()).isEqualByComparingTo("0.2");
        Line physical = parsed.lines().get(4);
        assertThat(physical.weight()).isEqualByComparingTo("0");
        assertThat(physical.basis()).isEqualTo("오손 기록 없음");
        // 파서가 읽은 기여도의 합이 종합 점수와 같다(문장과 계산이 어긋나지 않았다).
        assertThat(parsed.lines().stream().map(Line::contribution).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo(outcome.finalScore());
    }

    @Test
    @DisplayName("점수를 계산하지 않은 문장은 기준 점수가 없고, 점수 없는 평가축은 값이 비어 있다")
    void notEvaluable() {
        Map<CriterionType, AxisScore> scores = new EnumMap<>(CriterionType.class);
        scores.put(CriterionType.DEMAND, new AxisScore(new BigDecimal("40"), "대출 있음"));
        var outcome = calculator.calculate(scores, weights("0.5", "0.5", "0", "0", "0"), new BigDecimal("60"), "v1");
        var parsed = CompositeReasonParser.parse(outcome.reason());

        assertThat(outcome.finalScore()).isNull();
        assertThat(parsed.threshold()).isNull();
        assertThat(parsed.lines()).hasSize(5);
        Line rarity = parsed.lines().get(1);
        assertThat(rarity.criterionType()).isEqualTo(CriterionType.RARITY);
        assertThat(rarity.score()).isNull();
        assertThat(rarity.weight()).isNull();
        assertThat(parsed.lines().get(0).score()).isEqualByComparingTo("40");
    }

    @Test
    @DisplayName("비어 있거나 형식이 다른 문장은 빈 결과다")
    void unrecognized() {
        assertThat(CompositeReasonParser.parse(null).lines()).isEmpty();
        assertThat(CompositeReasonParser.parse("").threshold()).isNull();
        var parsed = CompositeReasonParser.parse("A 근거\n- 알 수 없는 줄\n- 수요성 많음");
        assertThat(parsed.lines()).isEmpty();
        assertThat(parsed.threshold()).isNull();
    }
}
