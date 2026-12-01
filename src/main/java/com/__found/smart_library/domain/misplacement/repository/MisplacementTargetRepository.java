package com.__found.smart_library.domain.misplacement.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.List;
import org.springframework.stereotype.Repository;

/**
 * 회차의 오배치 관측과 유효한 이동 완료 여부(한 쿼리). 조치 현황과 회차 확정이 같은 결과를 쓴다.
 * 규칙은 {@link com.__found.smart_library.domain.misplacement.service.MisplacementValidity} 와 같다.
 */
@Repository
public class MisplacementTargetRepository {

    private static final String SQL = """
            select t.observation_id, t.book_id, t.detected_shelf_id, b.expected_shelf_id,
                   (d.decision_id is not null) as relocated
            from (select o.observation_id, o.detected_shelf_id,
                         case when o.analysis_status = 'MISPLACED' then o.book_id else r.final_book_id end as book_id
                  from book_observation o
                  left join review r on r.observation_id = o.observation_id
                  where o.scan_session_id = :sessionId
                    and (o.analysis_status = 'MISPLACED'
                         or (o.analysis_status = 'REVIEW_REQUIRED' and r.final_status = 'MISPLACED'))) t
            left join book b on b.book_id = t.book_id
            left join misplacement_decision d
                   on d.observation_id = t.observation_id and d.decision = 'RELOCATED'
                  and d.invalidated_at is null and d.book_id = t.book_id
                  and d.expected_shelf_id = b.expected_shelf_id
            order by t.observation_id
            """;

    @PersistenceContext
    private EntityManager em;

    public List<MisplacementTarget> findBySession(Long sessionId) {
        @SuppressWarnings("unchecked")
        List<Object[]> rows = em.createNativeQuery(SQL).setParameter("sessionId", sessionId).getResultList();
        return rows.stream().map(r -> new MisplacementTarget(toLong(r[0]), toLong(r[1]), toLong(r[2]), toLong(r[3]),
                Boolean.TRUE.equals(r[4]))).toList();
    }

    private static Long toLong(Object value) {
        return value == null ? null : ((Number) value).longValue();
    }
}
