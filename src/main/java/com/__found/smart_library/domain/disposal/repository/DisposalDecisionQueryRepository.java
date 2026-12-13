package com.__found.smart_library.domain.disposal.repository;

import com.__found.smart_library.domain.disposal.entity.DisposalAction;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.TypedQuery;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/** 조치 목록 조회. 조치·회차·도서·현재 서가를 한 쿼리로 읽어 N+1 이 없다. */
@Repository
public class DisposalDecisionQueryRepository {

    private static final String SELECT = """
            select new com.__found.smart_library.domain.disposal.repository.DisposalDecisionRow(
                d.id, ss.id, ss.sessionName, d.evaluationId, b.id, b.title, b.registrationNo, b.callNumberRaw,
                d.finalScore, d.decision, d.memo, d.decidedBy, d.decidedAt, s.id, s.shelfCode, s.zone, s.floorNo,
                s.shelfNo, s.levelNo, s.mapX, s.mapY, s.mapZ)
            """;
    private static final String FROM = """
            from DisposalDecision d
            join ScanSession ss on ss.id = d.scanSessionId
            join Book b on b.id = d.bookId
            left join b.currentShelf s
            where 1 = 1
            """;

    @PersistenceContext
    private EntityManager em;

    /** 최근 조치 순(같으면 조치 ID 가 큰 순). zone 은 회차의 자료실이다. */
    public List<DisposalDecisionRow> find(DisposalAction decision, String zone, int offset, int limit) {
        TypedQuery<DisposalDecisionRow> query = em.createQuery(
                SELECT + FROM + filters(decision, zone) + " order by d.decidedAt desc, d.id desc",
                DisposalDecisionRow.class);
        bind(query, decision, zone);
        return query.setFirstResult(offset).setMaxResults(limit).getResultList();
    }

    public long count(DisposalAction decision, String zone) {
        TypedQuery<Long> query = em.createQuery("select count(d) " + FROM + filters(decision, zone), Long.class);
        bind(query, decision, zone);
        return query.getSingleResult();
    }

    public Optional<DisposalDecisionRow> findByEvaluationId(Long evaluationId) {
        return em.createQuery(SELECT + FROM + " and d.evaluationId = :evaluationId", DisposalDecisionRow.class)
                .setParameter("evaluationId", evaluationId)
                .getResultStream().findFirst();
    }

    public Optional<DisposalDecisionRow> findById(Long decisionId) {
        return em.createQuery(SELECT + FROM + " and d.id = :id", DisposalDecisionRow.class)
                .setParameter("id", decisionId)
                .getResultStream().findFirst();
    }

    private static String filters(DisposalAction decision, String zone) {
        return (decision == null ? "" : " and d.decision = :decision") + (zone == null ? "" : " and ss.targetArea = :zone");
    }

    private static void bind(TypedQuery<?> query, DisposalAction decision, String zone) {
        if (decision != null) {
            query.setParameter("decision", decision);
        }
        if (zone != null) {
            query.setParameter("zone", zone);
        }
    }
}
