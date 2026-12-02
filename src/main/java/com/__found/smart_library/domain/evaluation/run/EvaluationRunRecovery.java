package com.__found.smart_library.domain.evaluation.run;

import java.time.Clock;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 서버가 다시 뜰 때, 이전 실행이 끝나지 못한 평가(PENDING·RUNNING)를 실패로 바꾼다. 자동으로 재개하지 않으며 사서가
 * 재시도하면 된다. 단일 서버 기준이므로 기동 시점의 진행 중 평가는 모두 중단된 것으로 본다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EvaluationRunRecovery {

    static final String MESSAGE = "서버 재시작으로 평가가 중단되었습니다. 재시도해 주세요.";

    private final EvaluationRunRepository runRepository;
    private final Clock clock;

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void failInterruptedRuns() {
        int count = runRepository.failInterrupted(MESSAGE, LocalDateTime.now(clock));
        if (count > 0) {
            log.warn("재시작으로 중단된 가치평가 {}건을 실패 처리했습니다.", count);
        }
    }
}
