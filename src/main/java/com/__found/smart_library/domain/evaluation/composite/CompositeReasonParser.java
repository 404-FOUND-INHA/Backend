package com.__found.smart_library.domain.evaluation.composite;

import com.__found.smart_library.domain.evaluation.entity.CriterionType;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 종합 평가의 선정 근거 문장(BookEvaluation.evaluationReason)에서 평가에 실제로 쓴 값을 꺼낸다. 문장은
 * {@link CompositeScoreCalculator} 가 만들며, 점수·가중치·기여도·근거를 평가 시점 그대로 담는 유일한 기록이다
 * (평가축별 근거 문장은 따로 저장하지 않는다). 형식이 바뀌면 {@code CompositeReasonParserTest} 가 깨지므로 함께 고친다.
 *
 * <pre>
 * 종합 점수 78.00점으로 기준 점수 60.00점 이상이라 폐기 검토 후보입니다. (평가 설정 v1)
 * 기여도가 가장 큰 평가축: 수요성 28.70점
 * - 수요성 82.00점 × 0.3500 = 28.70점 · 최근 3년 대출 0건, ...
 * - 희소성 점수 없음
 * </pre>
 * 형식에 맞지 않는 줄은 건너뛴다.
 */
public final class CompositeReasonParser {

    /** 평가축 한 줄. 점수가 없으면 score·weight·contribution 이 null 이다(가중치는 그 줄에 없다). */
    public record Line(CriterionType criterionType, BigDecimal score, BigDecimal weight, BigDecimal contribution,
                       String basis) {
    }

    /** threshold 는 점수를 계산하지 않은(평가 불가) 문장이면 null 이다. */
    public record Parsed(BigDecimal threshold, List<Line> lines) {
    }

    private static final String NUMBER = "(\\d+(?:\\.\\d+)?)";
    private static final Pattern THRESHOLD = Pattern.compile("기준 점수 " + NUMBER + "점");

    private CompositeReasonParser() {
    }

    public static Parsed parse(String reason) {
        if (reason == null || reason.isBlank()) {
            return new Parsed(null, List.of());
        }
        BigDecimal threshold = null;
        Matcher t = THRESHOLD.matcher(reason.lines().findFirst().orElse(""));
        if (t.find()) {
            threshold = new BigDecimal(t.group(1));
        }
        List<Line> lines = new ArrayList<>();
        for (String text : reason.lines().toList()) {
            for (CriterionType type : CriterionType.values()) {
                Line line = parseLine(type, text.strip());
                if (line != null) {
                    lines.add(line);
                    break;
                }
            }
        }
        return new Parsed(threshold, lines);
    }

    private static Line parseLine(CriterionType type, String text) {
        String prefix = "- " + CompositeScoreCalculator.label(type) + " ";
        if (!text.startsWith(prefix)) {
            return null;
        }
        String rest = text.substring(prefix.length());
        Matcher scored = Pattern.compile("^" + NUMBER + "점 × " + NUMBER + " = " + NUMBER + "점(?: \\(가중치 0이라 반영하지 않음\\))?"
                + "(?: · (.*))?$").matcher(rest);
        if (scored.matches()) {
            return new Line(type, new BigDecimal(scored.group(1)), new BigDecimal(scored.group(2)),
                    new BigDecimal(scored.group(3)), scored.group(4));
        }
        if (rest.startsWith("점수 없음")) {
            return new Line(type, null, null, null, null);
        }
        return null;
    }
}
