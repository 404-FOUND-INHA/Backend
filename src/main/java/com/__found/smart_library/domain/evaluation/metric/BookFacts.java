package com.__found.smart_library.domain.evaluation.metric;

/**
 * 도서 평가 화면에 보여 주는 현재 사실. recentLoanCount 는 최근 recentLoanYears 년의 대출 건수(수요성과 같은 기준),
 * copyCount 는 자기 자신을 포함한 같은 청구기호의 도서 수(제적 제외, 중복성과 같은 기준)이다.
 */
public record BookFacts(int recentLoanYears, int recentLoanCount, int copyCount) {
}
