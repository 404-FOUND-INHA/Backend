package com.__found.smart_library.domain.misplacement.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.TypedQuery;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/** 오배치 조치 조회. 조치·관측·검토·도서·서가·조치자를 한 쿼리로 읽어 N+1 이 없다. */
@Repository
public class MisplacementDecisionQueryRepository {

    private static final String SELECT = """
            select new com.__found.smart_library.domain.misplacement.repository.MisplacementDecisionRow(
                d.id, d.scanSessionId, d.observationId, b.id, b.title, b.registrationNo, b.callNumberRaw,
                d.decision, d.memo, ds.id, ds.shelfCode, es.id, es.shelfCode, cs.id, cs.shelfCode,
                d.decidedBy, u.name, d.decidedAt,
                o.analysisStatus, o.statusReason, o.bookId, r.finalStatus, r.finalBookId, b.expectedShelf.id,
                d.invalidatedAt, d.invalidatedReason)
            from MisplacementDecision d
            join BookObservation o on o.id = d.observationId
            left join Review r on r.observationId = d.observationId
            join Book b on b.id = d.bookId
            join Shelf ds on ds.id = d.detectedShelfId
            left join Shelf es on es.id = d.expectedShelfId
            left join b.currentShelf cs
            left join AppUser u on u.id = d.decidedBy
            where 1 = 1
            """;

    @PersistenceContext
    private EntityManager em;

    public Optional<MisplacementDecisionRow> findById(Long decisionId) {
        return em.createQuery(SELECT + " and d.id = :id", MisplacementDecisionRow.class)
                .setParameter("id", decisionId)
                .getResultStream().findFirst();
    }

    public Optional<MisplacementDecisionRow> findByObservation(Long sessionId, Long observationId) {
        return em.createQuery(SELECT + " and d.scanSessionId = :sessionId and d.observationId = :observationId",
                        MisplacementDecisionRow.class)
                .setParameter("sessionId", sessionId)
                .setParameter("observationId", observationId)
                .getResultStream().findFirst();
    }

    /** 회차(와 발견 서가)의 조치. 발견 서가 코드, 관측 ID 순이다. */
    public List<MisplacementDecisionRow> findBySession(Long sessionId, Long shelfId) {
        TypedQuery<MisplacementDecisionRow> query = em.createQuery(SELECT + " and d.scanSessionId = :sessionId"
                + (shelfId == null ? "" : " and d.detectedShelfId = :shelfId")
                + " order by ds.shelfCode, d.observationId", MisplacementDecisionRow.class);
        query.setParameter("sessionId", sessionId);
        if (shelfId != null) {
            query.setParameter("shelfId", shelfId);
        }
        return query.getResultList();
    }
}
