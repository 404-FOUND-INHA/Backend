package com.__found.smart_library.domain.evaluation.run;

import com.__found.smart_library.global.exception.BusinessException;
import com.__found.smart_library.global.exception.ErrorCode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 평가 실행 행을 짧은 트랜잭션으로 갱신한다. 외부 호출 중에는 DB 연결을 잡지 않도록 갱신마다 따로 커밋한다.
 * 항상 새 트랜잭션(REQUIRES_NEW)이라, 이미 커밋된 트랜잭션의 afterCommit 단계에서 불러도 변경이 실제로 저장된다.
 */
@Component
@RequiredArgsConstructor
public class EvaluationRunProgress {

    private final EvaluationRunRepository runRepository;
    private final Clock clock;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void update(Long runId, Consumer<EvaluationRun> change) {
        EvaluationRun run = runRepository.findById(runId)
                .orElseThrow(() -> new BusinessException(ErrorCode.EVALUATION_NOT_FOUND));
        change.accept(run);
    }

    /** 아직 끝나지 않은(PENDING·RUNNING) 실행을 재시도 가능한 FAILED 로 바꾼다. 이미 끝난 실행은 건드리지 않는다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFailed(Long runId, String message, List<EvaluationRun.Failure> failures) {
        runRepository.findById(runId).filter(r -> r.getStatus().isActive())
                .ifPresent(r -> r.fail(message, failures, LocalDateTime.now(clock)));
    }
}
