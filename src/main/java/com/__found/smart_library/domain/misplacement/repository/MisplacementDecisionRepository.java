package com.__found.smart_library.domain.misplacement.repository;

import com.__found.smart_library.domain.misplacement.entity.MisplacementDecision;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MisplacementDecisionRepository extends JpaRepository<MisplacementDecision, Long> {

    Optional<MisplacementDecision> findByObservationId(Long observationId);
}
