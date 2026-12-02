package com.__found.smart_library.domain.evaluation.query;

import com.__found.smart_library.domain.book.entity.LifecycleStatus;
import com.__found.smart_library.domain.book.entity.LoanStatus;
import com.__found.smart_library.domain.evaluation.entity.CandidateStatus;
import com.__found.smart_library.domain.evaluation.entity.CriterionType;
import com.__found.smart_library.domain.evaluation.entity.EvaluationType;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 도서 평가 상세. composite 는 Backend 종합 결과(선정 근거 포함)이고, axes 는 평가축별 결과이다.
 * 각 축의 evaluatorType 으로 JEV 원본(희소성·내용 유효성)과 Backend 계산(수요성·중복성·물리적 상태)을 구분한다.
 * jev 는 이 회차의 JEV 평가 정보이며 JEV 결과가 없으면 null 이다.
 */
public record EvaluationDetailResponse(
        Long sessionId,
        BookInfo book,
        ShelfInfo shelf,
        Composite composite,
        JevInfo jev,
        List<Axis> axes,
        List<Contribution> contributions,
        Facts facts) {

    /** copyNumber(복본기호)·publishedYear 는 없으면 null 이다. */
    public record BookInfo(Long bookId, String registrationNo, String title, String author, String callNumber,
                           LifecycleStatus lifecycleStatus, LoanStatus loanStatus, String copyNumber,
                           Integer publishedYear) {
    }

    /**
     * finalScore 는 평가 불가이면 null, profileVersion 은 계산에 쓴 평가 설정 버전이다. threshold 는 그 평가에 쓴 기준 점수
     * (선정 근거 문장에서 꺼낸 값이며, 점수를 계산하지 않았으면 null)로 지금의 설정과 다를 수 있다.
     */
    public record Composite(Long evaluationId, BigDecimal finalScore, CandidateStatus candidateStatus,
                            String profileVersion, String reason, LocalDateTime evaluatedAt, BigDecimal threshold) {
    }

    /**
     * 평가축별로 종합 점수에 반영한 값(평가 시점 그대로). score·weight·contribution 은 점수가 없는 평가축이면 null,
     * weight 는 0~1(합 1), contribution = score × weight 를 소수 둘째 자리로 반올림한 표시값이다.
     * exactContribution 은 반올림 전 값(score × weight)이며, 종합 점수는 이 값을 모두 더한 뒤 한 번 반올림하므로
     * 표시값(contribution)의 합은 종합 점수와 0.01 단위로 다를 수 있다. 합을 검증하거나 판정과 맞춰 볼 때는 이 값을 쓴다. basis 는 점수의 근거 문장이며 없으면 null 이다.
     * 평가축 순서는 CriterionType 순서다. 선정 근거 문장에 없는 평가축은 빠진다.
     */
    public record Contribution(CriterionType criterionType, BigDecimal score, BigDecimal weight,
                               BigDecimal contribution, BigDecimal exactContribution, String basis) {
    }

    /** 화면에 함께 보여 주는 현재 사실. 도서 정보를 읽을 수 없으면 전체가 null 이다. */
    public record Facts(int recentLoanYears, int recentLoanCount, int copyCount) {
    }

    public record JevInfo(Long evaluationId, String modelVersion, LocalDateTime evaluatedAt) {
    }

    /** confidence·selectedGrade·probabilityDistribution 은 JEV 평가축에만 있다. */
    public record Axis(CriterionType criterionType, EvaluationType evaluatorType, String modelVersion,
                       BigDecimal rawScore, BigDecimal normalizedScore, BigDecimal confidence,
                       Integer selectedGrade, Map<String, BigDecimal> probabilityDistribution) {
    }
}
