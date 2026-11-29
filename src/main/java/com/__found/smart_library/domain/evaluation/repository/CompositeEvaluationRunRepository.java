package com.__found.smart_library.domain.evaluation.repository;

import com.__found.smart_library.domain.evaluation.entity.CompositeEvaluationRun;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface CompositeEvaluationRunRepository extends JpaRepository<CompositeEvaluationRun, Long> {

    /** 종합 평가를 가장 최근에 실행한 회차. 실행 시각이 같으면 나중에 기록한 실행(이력 ID 가 큰 쪽)이다. */
    @Query("""
            select r.scanSessionId from CompositeEvaluationRun r
            order by r.executedAt desc, r.id desc
            limit 1
            """)
    Optional<Long> findLatestSessionId();
}
