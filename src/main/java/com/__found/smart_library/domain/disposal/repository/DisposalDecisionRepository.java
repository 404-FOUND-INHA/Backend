package com.__found.smart_library.domain.disposal.repository;

import com.__found.smart_library.domain.disposal.entity.DisposalDecision;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DisposalDecisionRepository extends JpaRepository<DisposalDecision, Long> {

    Optional<DisposalDecision> findByEvaluationId(Long evaluationId);
}
