package com.__found.smart_library.domain.evaluation.run;

/** 회차 가치평가 실행 상태. 점검 회차 상태(IN_PROGRESS·REVIEW·COMPLETED)와 별개이다. */
public enum EvaluationRunStatus {
    /** 평가를 한 번도 실행하지 않았다(실행 이력 없음). DB 에는 저장하지 않고 조회 응답에서만 쓴다. */
    NOT_STARTED,
    PENDING,
    RUNNING,
    COMPLETED,
    /** 일부 도서의 JEV 평가가 실패했지만 종합 평가는 끝났다. */
    PARTIALLY_FAILED,
    FAILED;

    /** 진행 중(PENDING·RUNNING)인 상태들. */
    public static final java.util.Set<EvaluationRunStatus> ACTIVE_STATUSES = java.util.EnumSet.of(PENDING, RUNNING);

    public boolean isActive() {
        return this == PENDING || this == RUNNING;
    }
}
