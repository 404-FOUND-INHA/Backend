package com.__found.smart_library.domain.scan.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.List;
import org.springframework.stereotype.Repository;

/**
 * 회차 삭제 전용 일괄 SQL. 엔티티를 읽지 않고 회차 ID 기준으로 한 번에 지우므로 관측 수와 무관하게 쿼리 수가 고정이다.
 * JPA 연관관계·Cascade 에 기대지 않고 FK 순서를 서비스가 명시적으로 지킨다.
 *
 * <p>트랜잭션은 호출하는 서비스가 연다. 이 클래스는 락을 잡거나 검증하지 않는다.
 */
@Repository
public class ScanSessionDeleteRepository {

    /** 확정 전 회차에 있어서는 안 되는 결과 데이터 건수. */
    public record DependentResults(long missingCandidates, long evaluations) {
        public boolean exists() {
            return missingCandidates > 0 || evaluations > 0;
        }
    }

    @PersistenceContext
    private EntityManager em;

    /**
     * 회차의 점검 대상 자료실. 엔티티를 영속성 컨텍스트에 올리지 않으려고 네이티브로 읽는다(이후 FOR UPDATE 조회가
     * 오래된 상태를 돌려주지 않게 한다). 회차가 없으면 빈 목록, 있으면 원소 1개(자료실이 없으면 null)이다.
     */
    @SuppressWarnings("unchecked")
    public List<String> findTargetArea(Long sessionId) {
        return em.createNativeQuery("select target_area from scan_session where scan_session_id = :id")
                .setParameter("id", sessionId)
                .getResultList();
    }

    /** 회차에 연결된 소재불명 후보·평가 결과 건수(삭제 대상 관측을 가리키는 평가 포함). */
    public DependentResults countDependentResults(Long sessionId) {
        Object[] row = (Object[]) em.createNativeQuery("""
                select (select count(*) from missing_candidate where scan_session_id = :id),
                       (select count(*) from book_evaluation e
                         where e.scan_session_id = :id
                            or e.observation_id in (select observation_id from book_observation
                                                    where scan_session_id = :id))
                """).setParameter("id", sessionId).getSingleResult();
        return new DependentResults(((Number) row[0]).longValue(), ((Number) row[1]).longValue());
    }

    // ---- 독립 업무 데이터: 삭제하지 않고 회차 참조만 해제 ----

    public int detachConditionReports(Long sessionId) {
        return update("update book_condition_report set scan_session_id = null where scan_session_id = :id", sessionId);
    }

    public int detachWorkTasks(Long sessionId) {
        return update("update work_task set scan_session_id = null where scan_session_id = :id", sessionId);
    }

    // ---- 회차 종속 데이터: FK 의 자식부터 삭제 ----

    public int deleteMisplacementDecisions(Long sessionId) {
        return update("delete from misplacement_decision where scan_session_id = :id", sessionId);
    }

    public int deleteReviews(Long sessionId) {
        return update("""
                delete from review where observation_id in
                  (select observation_id from book_observation where scan_session_id = :id)
                """, sessionId);
    }

    public int deleteMatchCandidates(Long sessionId) {
        return update("""
                delete from observation_match_candidate where observation_id in
                  (select observation_id from book_observation where scan_session_id = :id)
                """, sessionId);
    }

    public int deleteObservations(Long sessionId) {
        return update("delete from book_observation where scan_session_id = :id", sessionId);
    }

    public int deleteAssignees(Long sessionId) {
        return update("delete from scan_session_assignee where scan_session_id = :id", sessionId);
    }

    public int deleteSessionShelves(Long sessionId) {
        return update("delete from scan_session_shelf where scan_session_id = :id", sessionId);
    }

    public int deleteSession(Long sessionId) {
        return update("delete from scan_session where scan_session_id = :id", sessionId);
    }

    private int update(String sql, Long sessionId) {
        return em.createNativeQuery(sql).setParameter("id", sessionId).executeUpdate();
    }
}
