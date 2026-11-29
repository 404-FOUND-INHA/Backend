package com.__found.smart_library.domain.scan.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * 회차 삭제 API(DELETE /api/scan-sessions/{id}) 기능·정합성 테스트. 실제 커밋으로 검증하며 prefix 데이터만 정리한다.
 * 롤백은 {@link ScanSessionDeleteRollbackTest}, 동시성은 {@link ScanSessionDeleteConcurrencyTest}, 조회 스냅샷은
 * {@link ScanSessionQuerySnapshotTest} 에서 다룬다.
 */
@Import(com.__found.smart_library.domain.observation.controller.VisionTestParserConfig.class)
class ScanSessionDeleteTest extends ScanSessionDeleteTestSupport {

    // ---- 상태별 삭제 ----

    @Test
    @DisplayName("진행 중(IN_PROGRESS) 회차를 삭제하면 회차·대상 서가 연결·담당자가 사라지고 200 이다")
    void delete_inProgress_removesSessionAndShelves() throws Exception {
        Fixture fx = fixture("IN_PROGRESS", 2);
        insertAssignee(fx.sessionId(), otherUserId);

        MvcResult result = deleteSession(fx.sessionId());

        assertThat(status(result)).isEqualTo(200);
        assertThat(json(result).get("success").asBoolean()).isTrue();
        assertThat(sessionExists(fx.sessionId())).isFalse();
        assertThat(count("select count(*) from scan_session_shelf where scan_session_id = ?", fx.sessionId())).isZero();
        assertThat(count("select count(*) from scan_session_assignee where scan_session_id = ?", fx.sessionId()))
                .isZero();
        // 서가 마스터는 남는다.
        assertThat(count("select count(*) from shelf where zone = ?", fx.zone())).isEqualTo(2);
    }

    @Test
    @DisplayName("검토 단계(REVIEW) 회차를 삭제하면 관측·후보·검토·서가 연결이 모두 사라진다")
    void delete_review_removesAllDependentData() throws Exception {
        Populated p = populate("REVIEW");
        Long id = p.fx().sessionId();
        assertThat(observationCount(id)).isEqualTo(3);

        assertThat(status(deleteSession(id))).isEqualTo(200);

        assertThat(sessionExists(id)).isFalse();
        assertThat(observationCount(id)).isZero();
        assertThat(count("select count(*) from observation_match_candidate where observation_id in (?, ?, ?)",
                p.observations().get(0), p.observations().get(1), p.observations().get(2))).isZero();
        assertThat(count("select count(*) from review where review_id = ?", p.review())).isZero();
        assertThat(count("select count(*) from scan_session_shelf where scan_session_id = ?", id)).isZero();
        assertThat(count("select count(*) from scan_session_assignee where scan_session_id = ?", id)).isZero();
    }

    @Test
    @DisplayName("확정된(COMPLETED) 회차는 409 SCAN_011 이고 아무 데이터도 바뀌지 않는다")
    void delete_completed_conflictAndUnchanged() throws Exception {
        Populated p = populate("COMPLETED");
        Map<String, Object> before = snapshot(p.fx().sessionId());

        assertError(deleteSession(p.fx().sessionId()), 409, "SCAN_011");

        assertThat(snapshot(p.fx().sessionId())).isEqualTo(before);
        assertThat(sessionStatus(p.fx().sessionId())).isEqualTo("COMPLETED");
    }

    @Test
    @DisplayName("없는 회차는 404 SCAN_001 이고, 이미 삭제한 회차를 다시 삭제해도 404 SCAN_001 이다")
    void delete_notFoundAndRepeated_returns404() throws Exception {
        assertError(deleteSession(Long.MAX_VALUE), 404, "SCAN_001");

        Fixture fx = fixture("IN_PROGRESS", 1);
        assertThat(status(deleteSession(fx.sessionId()))).isEqualTo(200);
        assertError(deleteSession(fx.sessionId()), 404, "SCAN_001");
        assertThat(count("select count(*) from audit_log where entity_type = 'SCAN_SESSION' and entity_id = ?",
                fx.sessionId())).isEqualTo(1);
    }

    @Test
    @DisplayName("자료실 정보가 없는 회차도 삭제된다")
    void delete_sessionWithoutZone_isDeleted() throws Exception {
        Fixture fx = fixture("IN_PROGRESS", 0);
        jdbc.update("update scan_session set target_area = null where scan_session_id = ?", fx.sessionId());

        assertThat(status(deleteSession(fx.sessionId()))).isEqualTo(200);
        assertThat(sessionExists(fx.sessionId())).isFalse();
    }

    // ---- 인증·권한 ----

    @Test
    @DisplayName("토큰이 없으면 401, 사서가 아니면 403 이고 데이터는 그대로이다")
    void delete_authAndRole() throws Exception {
        Populated p = populate("REVIEW");
        Map<String, Object> before = snapshot(p.fx().sessionId());

        MvcResult noToken = mockMvc.perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/scan-sessions/" + p.fx().sessionId())).andReturn();
        assertThat(status(noToken)).isEqualTo(401);
        assertError(deleteSessionAs(p.fx().sessionId(), "ROLE_STUDENT_WORKER"), 403, "COMMON_005");

        assertThat(snapshot(p.fx().sessionId())).isEqualTo(before);
    }

    // ---- 삭제 이후 ----

    @Test
    @DisplayName("삭제한 회차는 상세 404 이고 목록에서 사라지며, 같은 자료실에 새 회차를 만들 수 있다")
    void delete_thenQueriesAndNewSession() throws Exception {
        Fixture fx = fixture("REVIEW", 1);
        // 삭제 전에는 미완료 회차가 있어 같은 자료실에 새 회차를 만들 수 없다.
        assertError(createSession(fx.zone()), 409, "SCAN_002");

        assertThat(status(deleteSession(fx.sessionId()))).isEqualTo(200);

        MvcResult detail = mockMvc.perform(get("/api/scan-sessions/" + fx.sessionId()).with(librarian())).andReturn();
        assertError(detail, 404, "SCAN_001");
        MvcResult list = mockMvc.perform(get("/api/scan-sessions?size=100").with(librarian())).andReturn();
        assertThat(status(list)).isEqualTo(200);
        for (JsonNode item : json(list).get("data").get("content")) {
            assertThat(item.get("id").asLong()).isNotEqualTo(fx.sessionId());
        }

        MvcResult created = createSession(fx.zone());
        assertThat(status(created)).isEqualTo(201);
        assertThat(json(created).get("data").get("id").asLong()).isNotEqualTo(fx.sessionId());
        assertThat(count("select count(*) from scan_session where target_area = ?", fx.zone())).isEqualTo(1);
    }

    // ---- 보존 ----

    @Test
    @DisplayName("오손 기록·현장 작업은 보존하고 회차 참조만 NULL 로 바꾸며 다른 필드와 도서·서가·사용자·대출은 그대로이다")
    void delete_preservesIndependentData() throws Exception {
        Populated p = populate("REVIEW");
        insertLoan(p.book());
        Map<String, Object> reportBefore = jdbc.queryForMap(
                "select * from book_condition_report where condition_report_id = ?", p.report());
        Map<String, Object> taskBefore = jdbc.queryForMap("select * from work_task where task_id = ?", p.task());
        Map<String, Object> bookBefore = jdbc.queryForMap("select * from book where book_id = ?", p.book());
        List<Map<String, Object>> shelvesBefore = jdbc.queryForList("select * from shelf where zone = ? "
                + "order by shelf_id", p.fx().zone());
        long users = count("select count(*) from app_user where user_id in (?, ?)", userId, otherUserId);
        List<Map<String, Object>> loansBefore = jdbc.queryForList("select * from loan where book_id = ?", p.book());

        assertThat(status(deleteSession(p.fx().sessionId()))).isEqualTo(200);

        Map<String, Object> reportAfter = jdbc.queryForMap(
                "select * from book_condition_report where condition_report_id = ?", p.report());
        assertThat(reportAfter.get("scan_session_id")).isNull();
        assertThat(withoutSession(reportAfter)).isEqualTo(withoutSession(reportBefore));
        Map<String, Object> taskAfter = jdbc.queryForMap("select * from work_task where task_id = ?", p.task());
        assertThat(taskAfter.get("scan_session_id")).isNull();
        assertThat(withoutSession(taskAfter)).isEqualTo(withoutSession(taskBefore));
        assertThat(jdbc.queryForMap("select * from book where book_id = ?", p.book())).isEqualTo(bookBefore);
        assertThat(jdbc.queryForList("select * from shelf where zone = ? order by shelf_id", p.fx().zone()))
                .isEqualTo(shelvesBefore);
        assertThat(count("select count(*) from app_user where user_id in (?, ?)", userId, otherUserId))
                .isEqualTo(users);
        assertThat(jdbc.queryForList("select * from loan where book_id = ?", p.book())).isEqualTo(loansBefore);
    }

    private static Map<String, Object> withoutSession(Map<String, Object> row) {
        Map<String, Object> copy = new java.util.LinkedHashMap<>(row);
        copy.remove("scan_session_id");
        return copy;
    }

    @Test
    @DisplayName("기존 REVIEW 감사 로그는 보존하고 SCAN_SESSION/DELETE 감사 로그를 1건 남긴다")
    void delete_recordsAuditAndKeepsReviewAudit() throws Exception {
        Populated p = populate("REVIEW");

        assertThat(status(deleteSession(p.fx().sessionId()))).isEqualTo(200);

        assertThat(count("select count(*) from audit_log where entity_type = 'REVIEW' and entity_id = ?",
                p.review())).isEqualTo(1);
        List<Map<String, Object>> logs = jdbc.queryForList("select * from audit_log where entity_type = "
                + "'SCAN_SESSION' and entity_id = ?", p.fx().sessionId());
        assertThat(logs).hasSize(1);
        Map<String, Object> log = logs.get(0);
        assertThat(log.get("action")).isEqualTo("DELETE");
        assertThat(log.get("actor_id")).isEqualTo(userId);
        assertThat(log.get("after_data")).isNull();
        JsonNode before = objectMapper.readTree(log.get("before_data").toString());
        assertThat(before.get("sessionName").asString()).isEqualTo("삭제 테스트 회차");
        assertThat(before.get("status").asString()).isEqualTo("REVIEW");
        assertThat(before.get("zone").asString()).isEqualTo(p.fx().zone());
        assertThat(before.get("shelfCount").asInt()).isEqualTo(2);
        assertThat(before.get("assigneeCount").asInt()).isEqualTo(1);
        assertThat(before.get("observationCount").asInt()).isEqualTo(3);
        assertThat(before.get("candidateCount").asInt()).isEqualTo(2);
        assertThat(before.get("reviewCount").asInt()).isEqualTo(1);
        assertThat(before.get("detachedConditionReportCount").asInt()).isEqualTo(1);
        assertThat(before.get("detachedWorkTaskCount").asInt()).isEqualTo(1);
    }

    @Test
    @DisplayName("다른 회차(미완료·확정)의 데이터는 하나도 바뀌지 않는다")
    void delete_leavesOtherSessionsUntouched() throws Exception {
        Populated target = populate("REVIEW");
        Populated otherOpen = populate("IN_PROGRESS");
        Populated completed = populate("COMPLETED");
        Map<String, Object> openBefore = snapshot(otherOpen.fx().sessionId());
        Map<String, Object> completedBefore = snapshot(completed.fx().sessionId());

        assertThat(status(deleteSession(target.fx().sessionId()))).isEqualTo(200);

        assertThat(snapshot(otherOpen.fx().sessionId())).isEqualTo(openBefore);
        assertThat(snapshot(completed.fx().sessionId())).isEqualTo(completedBefore);
    }

    // ---- 이상 데이터 ----

    @Test
    @DisplayName("미확정 회차에 소재불명 후보가 있으면 409 SCAN_012 이고 아무것도 삭제·변경되지 않는다")
    void delete_withMissingCandidate_conflictAndUnchanged() throws Exception {
        Populated p = populate("REVIEW");
        insertMissingCandidate(p.fx().sessionId(), p.book2());
        Map<String, Object> before = snapshot(p.fx().sessionId());

        assertError(deleteSession(p.fx().sessionId()), 409, "SCAN_012");

        assertThat(snapshot(p.fx().sessionId())).isEqualTo(before);
        assertThat(((List<?>) before.get("conditionReports"))).hasSize(1);   // 참조 해제도 일어나지 않았다
    }

    @Test
    @DisplayName("미확정 회차에 평가 결과가 있으면 409 SCAN_012 이고 평가·세부 결과 모두 그대로이다")
    void delete_withEvaluation_conflictAndUnchanged() throws Exception {
        Populated p = populate("REVIEW");
        Long evaluation = insertEvaluation(p.book2(), p.fx().sessionId(), null);
        insertCriterionResult(evaluation);
        Map<String, Object> before = snapshot(p.fx().sessionId());

        assertError(deleteSession(p.fx().sessionId()), 409, "SCAN_012");

        assertThat(snapshot(p.fx().sessionId())).isEqualTo(before);
        assertThat(count("select count(*) from evaluation_criterion_result where evaluation_id = ?", evaluation))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("회차 없이 저장됐지만 삭제 대상 관측을 가리키는 평가 결과가 있어도 409 SCAN_012 이다")
    void delete_withEvaluationPointingAtObservation_conflictAndUnchanged() throws Exception {
        Populated p = populate("REVIEW");
        Long evaluation = insertEvaluation(p.book2(), null, p.observations().get(0));
        insertCriterionResult(evaluation);
        Map<String, Object> before = snapshot(p.fx().sessionId());

        assertError(deleteSession(p.fx().sessionId()), 409, "SCAN_012");

        assertThat(snapshot(p.fx().sessionId())).isEqualTo(before);
        assertThat(count("select count(*) from book_evaluation where evaluation_id = ?", evaluation)).isEqualTo(1);
        assertThat(count("select count(*) from evaluation_criterion_result where evaluation_id = ?", evaluation))
                .isEqualTo(1);
    }

    private String sessionStatus(Long id) {
        return jdbc.queryForObject("select status from scan_session where scan_session_id = ?", String.class, id);
    }
}
