package com.__found.smart_library.domain.evaluation.run;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EvaluationRunRepository extends JpaRepository<EvaluationRun, Long> {

    Optional<EvaluationRun> findFirstByScanSessionIdOrderByIdDesc(Long scanSessionId);

    /** 마지막 갱신이 기준 시각보다 오래된, 주어진 상태의 실행. */
    java.util.List<EvaluationRun> findByStatusInAndUpdatedAtBefore(Collection<EvaluationRunStatus> statuses,
                                                                  LocalDateTime cutoff);

    boolean existsByScanSessionIdAndStatusIn(Long scanSessionId, Collection<EvaluationRunStatus> statuses);

    /** 서버 재시작으로 끝나지 못한 평가를 실패 처리한다. 반환값은 바꾼 행 수. */
    @Modifying
    @Query("""
            update EvaluationRun r set r.status = com.__found.smart_library.domain.evaluation.run.EvaluationRunStatus.FAILED,
                r.errorMessage = :message, r.completedAt = :now, r.updatedAt = :now
            where r.status in (com.__found.smart_library.domain.evaluation.run.EvaluationRunStatus.PENDING,
                com.__found.smart_library.domain.evaluation.run.EvaluationRunStatus.RUNNING)
            """)
    int failInterrupted(@Param("message") String message, @Param("now") LocalDateTime now);
}
