package com.__found.smart_library.domain.evaluation.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.__found.smart_library.domain.evaluation.composite.CompositeEvaluationService;
import com.__found.smart_library.domain.evaluation.jev.JevEvaluationService;
import com.__found.smart_library.domain.evaluation.repository.BookEvaluationRepository;
import com.__found.smart_library.domain.evaluation.service.SessionBookResolver;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;

/** 평가 실행을 읽는 단계의 DB 오류 처리. 평가 실행이 PENDING 으로 방치되지 않아야 한다. */
@ExtendWith(MockitoExtension.class)
class EvaluationRunExecutorTest {

    @Mock EvaluationRunRepository runRepository;
    @Mock EvaluationRunProgress progress;
    @Mock EvaluationRunTracker tracker;
    @Mock SessionBookResolver sessionBookResolver;
    @Mock BookEvaluationRepository evaluationRepository;
    @Mock JevEvaluationService jevService;
    @Mock CompositeEvaluationService compositeService;
    @Mock Clock clock;
    @InjectMocks EvaluationRunExecutor executor;

    @Test
    @DisplayName("실행 정보를 계속 읽지 못하면 재시도 가능한 FAILED 로 남긴다")
    void persistentLoadFailureMarksFailed() {
        when(runRepository.findById(7L)).thenThrow(new DataAccessResourceFailureException("db down"));

        executor.execute(7L);

        verify(runRepository, times(3)).findById(7L);
        verify(progress).markFailed(eq(7L), any(), any());
        verify(jevService, never()).evaluateSession(any(), any());
    }

    @Test
    @DisplayName("읽기 실패 뒤 실패 상태 저장까지 실패해도 예외를 던지지 않고 추적을 끝낸다(남은 행은 Reaper 가 정리)")
    void failureToMarkFailedDoesNotPropagate() {
        when(runRepository.findById(7L)).thenThrow(new DataAccessResourceFailureException("db down"));
        org.mockito.Mockito.doThrow(new DataAccessResourceFailureException("db still down"))
                .when(progress).markFailed(eq(7L), any(), any());

        executor.execute(7L);

        verify(tracker).end(7L);
    }

    @Test
    @DisplayName("일시적인 읽기 오류는 다시 읽어 복구하고 실패 처리하지 않는다")
    void transientLoadFailureRecovers() {
        EvaluationRun alreadyFinished = EvaluationRun.pending(1L, null);
        alreadyFinished.fail("이전 실패", List.of(), java.time.LocalDateTime.now());
        when(runRepository.findById(7L))
                .thenThrow(new DataAccessResourceFailureException("blip"))
                .thenReturn(Optional.of(alreadyFinished));

        executor.execute(7L);

        verify(runRepository, times(2)).findById(7L);
        verify(progress, never()).markFailed(any(), any(), any());
        assertThat(alreadyFinished.getStatus()).isEqualTo(EvaluationRunStatus.FAILED);
    }
}
