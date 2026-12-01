package com.__found.smart_library.domain.evaluation.run;

import com.__found.smart_library.global.exception.BusinessException;
import com.__found.smart_library.global.exception.ErrorCode;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 평가 실행 행을 짧은 트랜잭션으로 갱신한다. 외부 호출 중에는 DB 연결을 잡지 않도록 갱신마다 따로 커밋한다. */
@Component
@RequiredArgsConstructor
public class EvaluationRunProgress {

    private final EvaluationRunRepository runRepository;

    @Transactional
    public void update(Long runId, Consumer<EvaluationRun> change) {
        EvaluationRun run = runRepository.findById(runId)
                .orElseThrow(() -> new BusinessException(ErrorCode.EVALUATION_NOT_FOUND));
        change.accept(run);
    }
}
