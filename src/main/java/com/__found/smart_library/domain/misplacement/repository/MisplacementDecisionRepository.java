package com.__found.smart_library.domain.misplacement.repository;

import com.__found.smart_library.domain.misplacement.entity.MisplacementAction;
import com.__found.smart_library.domain.misplacement.entity.MisplacementDecision;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MisplacementDecisionRepository extends JpaRepository<MisplacementDecision, Long> {

    Optional<MisplacementDecision> findByObservationId(Long observationId);

    /** 같은 도서에 이 조치가 아닌 다른 조치(다른 관측)가 주어진 조치로 저장되어 있는가. */
    boolean existsByBookIdAndDecisionAndIdNot(Long bookId, MisplacementAction decision, Long id);
}
