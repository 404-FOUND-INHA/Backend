package com.__found.smart_library.domain.disposal.repository;

import com.__found.smart_library.domain.disposal.entity.DisposalDecision;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import com.__found.smart_library.domain.disposal.entity.DisposalAction;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DisposalDecisionRepository extends JpaRepository<DisposalDecision, Long> {

    Optional<DisposalDecision> findByEvaluationId(Long evaluationId);

    /** 이 회차에 저장된 폐기 조치가 하나라도 있는지. */
    boolean existsByScanSessionId(Long scanSessionId);

    /** 주어진 도서 중 어느 회차에서든 해당 조치가 저장된 도서 ID. */
    @Query("select distinct d.bookId from DisposalDecision d where d.bookId in :bookIds and d.decision = :decision")
    List<Long> findBookIdsByDecision(@Param("bookIds") Collection<Long> bookIds,
                                     @Param("decision") DisposalAction decision);
}
