package com.__found.smart_library.domain.evaluation.run;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 서버를 다시 띄우지 않아도, 진행 중으로 남은 채 아무도 맡고 있지 않은 평가를 실패로 바꾼다(재시도 가능하게).
 * 작업 제출·최초 조회·실패 상태 저장이 DB 장애로 모두 실패하면 PENDING/RUNNING 으로 남는데, 그대로 두면 재시도가
 * EVAL_007 로 막힌다. 주기적으로 확인하므로 DB 가 복구되면 곧 풀린다.
 *
 * <p>판단 기준은 이 서버의 {@link EvaluationRunTracker} 이다. 방금 등록되어 아직 추적을 시작하기 전인 실행을 건드리지
 * 않도록 마지막 갱신 후 {@link #GRACE} 가 지난 것만 본다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EvaluationRunReaper {

    static final Duration GRACE = Duration.ofMinutes(2);
    static final String MESSAGE = "평가가 비정상적으로 중단되었습니다. 재시도해 주세요.";

    private final EvaluationRunRepository runRepository;
    private final EvaluationRunProgress progress;
    private final EvaluationRunTracker tracker;
    private final Clock clock;

    @Scheduled(initialDelayString = "${app.evaluation.reap-interval:60s}",
            fixedDelayString = "${app.evaluation.reap-interval:60s}")
    public void failOrphanedRuns() {
        try {
            List<EvaluationRun> candidates = runRepository.findByStatusInAndUpdatedAtBefore(
                    EvaluationRunStatus.ACTIVE_STATUSES, LocalDateTime.now(clock).minus(GRACE));
            for (EvaluationRun run : candidates) {
                if (tracker.isInFlight(run.getId())) {
                    continue;
                }
                try {
                    progress.markFailed(run.getId(), MESSAGE, null);
                    log.warn("맡은 서버가 없는 가치평가를 실패 처리했습니다 runId={}", run.getId());
                } catch (RuntimeException e) {
                    log.warn("가치평가 실패 처리에 실패했습니다. 다음 주기에 다시 시도합니다 runId={}", run.getId(), e);
                }
            }
        } catch (RuntimeException e) {
            log.warn("멈춘 가치평가를 확인하지 못했습니다. 다음 주기에 다시 시도합니다.", e);
        }
    }
}
