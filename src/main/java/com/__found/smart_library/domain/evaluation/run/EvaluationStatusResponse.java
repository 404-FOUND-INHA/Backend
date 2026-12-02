package com.__found.smart_library.domain.evaluation.run;

import com.__found.smart_library.domain.scan.entity.ScanSessionStatus;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 회차 가치평가 진행 상태. 회차 상태(sessionStatus)와 평가 상태(status)는 별개이다(회차가 COMPLETED 여도 평가는 진행 중일 수 있다).
 *
 * <ul>
 *   <li>status: NOT_STARTED(실행 이력 없음) / PENDING / RUNNING / COMPLETED / PARTIALLY_FAILED / FAILED</li>
 *   <li>stage: JEV / COMPOSITE (실행 전·완료 후 실패 전에는 null일 수 있다)</li>
 *   <li>processedBooks: JEV 단계에서 처리한 도서 수(성공 + 실패 + 이미 평가되어 건너뜀). 최대 totalBooks</li>
 *   <li>jevSucceeded / jevFailed: 이 회차의 JEV 결과가 있는 / 이번 실행에서 실패한 도서 수</li>
 *   <li>evaluatedBooks / notEvaluable / disposalCandidates: 종합 평가 처리 / 판정 불가 / 폐기 검토 후보 도서 수(종합 평가 완료 후)</li>
 *   <li>retryable: 재시도(POST .../evaluations/retry) 가능 여부</li>
 * </ul>
 */
public record EvaluationStatusResponse(
        Long sessionId,
        ScanSessionStatus sessionStatus,
        EvaluationRunStatus status,
        EvaluationStage stage,
        int totalBooks,
        int processedBooks,
        int jevSucceeded,
        int jevFailed,
        int evaluatedBooks,
        int notEvaluable,
        int disposalCandidates,
        LocalDateTime startedAt,
        LocalDateTime completedAt,
        boolean retryable,
        String errorMessage,
        List<EvaluationRun.Failure> failures) {

    public static EvaluationStatusResponse notStarted(Long sessionId, ScanSessionStatus sessionStatus) {
        return new EvaluationStatusResponse(sessionId, sessionStatus, EvaluationRunStatus.NOT_STARTED, null,
                0, 0, 0, 0, 0, 0, 0, null, null, sessionStatus == ScanSessionStatus.COMPLETED, null, List.of());
    }

    public static EvaluationStatusResponse of(ScanSessionStatus sessionStatus, EvaluationRun run) {
        boolean retryable = sessionStatus == ScanSessionStatus.COMPLETED
                && (run.getStatus() == EvaluationRunStatus.FAILED
                || run.getStatus() == EvaluationRunStatus.PARTIALLY_FAILED);
        return new EvaluationStatusResponse(run.getScanSessionId(), sessionStatus, run.getStatus(), run.getStage(),
                run.getTotalBooks(), run.getProcessedBooks(), run.getJevSucceeded(), run.getJevFailed(),
                run.getEvaluatedBooks(), run.getNotEvaluable(), run.getDisposalCandidates(), run.getStartedAt(),
                run.getCompletedAt(), retryable, run.getErrorMessage(),
                run.getFailures() == null ? List.of() : run.getFailures());
    }
}
