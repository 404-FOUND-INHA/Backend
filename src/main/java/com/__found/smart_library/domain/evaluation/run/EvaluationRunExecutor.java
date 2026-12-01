package com.__found.smart_library.domain.evaluation.run;

import com.__found.smart_library.domain.evaluation.composite.CompositeEvaluationResponse;
import com.__found.smart_library.domain.evaluation.composite.CompositeEvaluationService;
import com.__found.smart_library.domain.evaluation.entity.EvaluationType;
import com.__found.smart_library.domain.evaluation.jev.JevEvaluationResponse;
import com.__found.smart_library.domain.evaluation.jev.JevEvaluationService;
import com.__found.smart_library.domain.evaluation.repository.BookEvaluationRepository;
import com.__found.smart_library.domain.evaluation.service.SessionBookResolver;
import com.__found.smart_library.global.config.AsyncConfig;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

/**
 * 회차 가치평가 1회를 실행한다: JEV 평가(기존 도서별 순차 로직) -> Backend 종합 평가. 별도 스레드에서 돌고, 어떤 오류도
 * 밖으로 던지지 않고 실행 행의 상태(FAILED 등)로 남긴다. 점검 확정 결과에는 영향을 주지 않는다.
 *
 * <p>JEV 결과가 이미 모두 있으면(이전 시도에서 종합 평가만 실패한 경우) JEV 를 다시 호출하지 않는다. 일부 도서의 JEV 가
 * 실패해도 종합 평가까지 진행하며 그 경우 최종 상태는 PARTIALLY_FAILED 이다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EvaluationRunExecutor {

    private final EvaluationRunRepository runRepository;
    private final EvaluationRunProgress progress;
    private final SessionBookResolver sessionBookResolver;
    private final BookEvaluationRepository evaluationRepository;
    private final JevEvaluationService jevService;
    private final CompositeEvaluationService compositeService;
    private final Clock clock;

    @Async(AsyncConfig.EVALUATION_EXECUTOR)
    public void execute(Long runId) {
        EvaluationRun run = runRepository.findById(runId).orElse(null);
        if (run == null || run.getStatus() != EvaluationRunStatus.PENDING) {
            return;
        }
        Long sessionId = run.getScanSessionId();
        Long actorId = run.getRequestedBy();
        List<EvaluationRun.Failure> failures = new ArrayList<>();
        try {
            progress.update(runId, r -> r.start(LocalDateTime.now(clock)));

            Set<Long> bookIds = sessionBookResolver.findConfirmedBookIds(sessionId);
            Set<Long> evaluated = bookIds.isEmpty() ? Set.of() : new HashSet<>(
                    evaluationRepository.findEvaluatedBookIds(sessionId, EvaluationType.JEV, bookIds));
            if (evaluated.size() >= bookIds.size()) {
                // 호출할 도서가 없다(대상 0권 포함). JEV 를 호출하지 않는다.
                progress.update(runId, r -> r.jevTargets(bookIds.size(), bookIds.size()));
            } else {
                JevEvaluationResponse response = jevService.evaluateSession(sessionId, listener(runId));
                response.failed().forEach(f -> failures.add(new EvaluationRun.Failure(f.bookId(), f.reason())));
            }

            progress.update(runId, EvaluationRun::toComposite);
            CompositeEvaluationResponse composite = compositeService.evaluateSession(sessionId, actorId);
            progress.update(runId, r -> r.completeComposite(composite.total(), composite.notEvaluable(),
                    composite.disposalReview(), failures, LocalDateTime.now(clock)));
        } catch (Exception e) {
            log.warn("가치평가 실패 runId={} sessionId={}: {}", runId, sessionId, e.toString());
            markFailed(runId, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), failures);
        }
    }

    private void markFailed(Long runId, String message, List<EvaluationRun.Failure> failures) {
        try {
            progress.update(runId, r -> r.fail(message, failures, LocalDateTime.now(clock)));
        } catch (RuntimeException e) {
            log.error("가치평가 실패 상태를 저장하지 못했습니다 runId={}", runId, e);
        }
    }

    private JevEvaluationService.ProgressListener listener(Long runId) {
        return new JevEvaluationService.ProgressListener() {
            @Override
            public void onTargets(int total, int alreadyEvaluated) {
                progress.update(runId, r -> r.jevTargets(total, alreadyEvaluated));
            }

            @Override
            public void onSucceeded(Long bookId) {
                progress.update(runId, EvaluationRun::jevSucceeded);
            }

            @Override
            public void onFailed(Long bookId, String reason) {
                progress.update(runId, EvaluationRun::jevFailed);
            }
        };
    }
}
