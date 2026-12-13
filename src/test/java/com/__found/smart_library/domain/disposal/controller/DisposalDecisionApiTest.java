package com.__found.smart_library.domain.disposal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.__found.smart_library.domain.user.entity.AppUser;
import com.__found.smart_library.domain.user.entity.UserRole;
import com.__found.smart_library.domain.user.repository.AppUserRepository;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** 폐기 조치 저장·목록 API 테스트(롤백). 동시 저장은 {@link DisposalDecisionConcurrencyTest} 에서 검증한다. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class DisposalDecisionApiTest {

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired AppUserRepository userRepository;

    private final String prefix = "DD" + UUID.randomUUID().toString().substring(0, 8);
    private Long userId;
    private Long shelfId;
    private Long sessionId;
    private int seq;

    @BeforeEach
    void setUp() {
        userId = userRepository.saveAndFlush(AppUser.builder().email(prefix + "@test.com").passwordHash("hash")
                .name("사서").role(UserRole.LIBRARIAN).build()).getId();
        shelfId = jdbc.queryForObject("insert into shelf (shelf_code, zone, floor_no, is_active, created_at, "
                + "updated_at) values (?, ?, 3, true, now(), now()) returning shelf_id", Long.class, prefix + "-S",
                prefix + "-Z");
        sessionId = session(prefix + "-Z");
    }

    @Test
    @DisplayName("처음 저장하면 조치를 만들고 도서·회차·현재 서가·조치 당시 점수와 함께 돌려준다")
    void decide_create() throws Exception {
        Long evaluationId = candidate(sessionId, "88.50");
        decide(evaluationId, "DISPOSE", "  표지 훼손  ", librarian())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.decision").value("DISPOSE"))
                .andExpect(jsonPath("$.data.memo").value("표지 훼손"))
                .andExpect(jsonPath("$.data.evaluationId").value(evaluationId))
                .andExpect(jsonPath("$.data.sessionId").value(sessionId))
                .andExpect(jsonPath("$.data.sessionName").value("폐기 조치 테스트"))
                .andExpect(jsonPath("$.data.finalScore").value(88.5))
                .andExpect(jsonPath("$.data.decidedBy").value(userId))
                .andExpect(jsonPath("$.data.title").value(prefix + "-도서1"))
                .andExpect(jsonPath("$.data.shelf.shelfCode").value(prefix + "-S"))
                .andExpect(jsonPath("$.data.shelf.zone").value(prefix + "-Z"));
        assertThat(audits(evaluationId, "CREATE")).isEqualTo(1);
    }

    @Test
    @DisplayName("다시 저장하면 바뀌고 감사 로그가 남으며, 같은 조치·메모면 그대로다")
    void decide_update_andUnchanged() throws Exception {
        Long evaluationId = candidate(sessionId, "70");
        decide(evaluationId, "HOLD", null, librarian()).andExpect(status().isOk());
        decide(evaluationId, "KEEP", "지역 자료", librarian())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.decision").value("KEEP"));
        decide(evaluationId, "KEEP", "지역 자료", librarian()).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select count(*) from disposal_decision where evaluation_id = ?", Long.class,
                evaluationId)).isEqualTo(1);
        assertThat(audits(evaluationId, "UPDATE")).isEqualTo(1);
    }

    @Test
    @DisplayName("후보가 아닌 평가는 409, 없는 평가·JEV 평가는 404, 잘못된 조치는 400, 근로생은 403이다")
    void decide_errors() throws Exception {
        Long keep = evaluation(sessionId, "BACKEND", "KEEP", "20");
        decide(keep, "DISPOSE", null, librarian())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DISPOSAL_001"));
        Long jev = evaluation(sessionId, "JEV", "UNDECIDED", null);
        decide(jev, "DISPOSE", null, librarian())
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("EVAL_006"));
        decide(Long.MAX_VALUE, "DISPOSE", null, librarian()).andExpect(status().isNotFound());
        Long candidate = candidate(sessionId, "80");
        decide(candidate, "DELETE", null, librarian()).andExpect(status().isBadRequest());
        decide(candidate, "DISPOSE", "x".repeat(501), librarian()).andExpect(status().isBadRequest());
        decide(candidate, "DISPOSE", null, worker()).andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("select count(*) from disposal_decision where evaluation_id in (?, ?)",
                Long.class, keep, candidate)).isZero();
    }

    @Test
    @DisplayName("목록은 조치·자료실로 거르고 최근 조치 순이며, 근로생도 조회할 수 있다")
    void list_filtersAndOrder() throws Exception {
        Long other = session(prefix + "-Y");
        Long a = candidate(sessionId, "90");
        Long b = candidate(sessionId, "80");
        Long c = candidate(other, "85");
        Long d = candidate(sessionId, "75");
        decide(a, "DISPOSE", null, librarian());
        decide(b, "DISPOSE", null, librarian());
        decide(c, "DISPOSE", null, librarian());
        decide(d, "KEEP", null, librarian());
        jdbc.update("update disposal_decision set decided_at = timestamp '2999-01-01 10:00:00' where evaluation_id = ?", a);
        jdbc.update("update disposal_decision set decided_at = timestamp '2999-01-01 11:00:00' where evaluation_id = ?", b);

        mockMvc.perform(get("/api/disposal-decisions").with(worker())
                        .param("decision", "DISPOSE").param("zone", " " + prefix + "-Z ").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.totalPages").value(2))
                .andExpect(jsonPath("$.data.content[0].evaluationId").value(b));
        mockMvc.perform(get("/api/disposal-decisions").with(worker()).param("zone", prefix + "-Z"))
                .andExpect(jsonPath("$.data.totalElements").value(3));
        mockMvc.perform(get("/api/disposal-decisions").with(worker()).param("decision", "NOPE"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/disposal-decisions")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("서가 상태는 같은 자료실의 다른 회차를 제외하고 정상 중복과 검토·오배치 관측 ID를 보존한다")
    void shelfStatus_isolatedAndCompact() throws Exception {
        Long other = session(prefix + "-Z");
        Long eval = candidate(sessionId, "89");
        Long book = jdbc.queryForObject("select book_id from book_evaluation where evaluation_id=?", Long.class, eval);
        decide(eval, "HOLD", "대기", librarian()).andExpect(status().isOk());
        decide(candidate(other, "90"), "DISPOSE", null, librarian()).andExpect(status().isOk());
        String sql = "insert into book_observation (scan_session_id, detected_shelf_id, detected_order, "
                + "book_id, analysis_status, received_at) values (?, ?, ?, ?, ?, now()) returning observation_id";
        jdbc.queryForObject(sql, Long.class, other, shelfId, 1, book, "NORMAL");
        jdbc.queryForObject(sql, Long.class, sessionId, shelfId, 1, book, "NORMAL");
        jdbc.queryForObject(sql, Long.class, sessionId, shelfId, 2, book, "NORMAL");
        Long misplaced = jdbc.queryForObject(sql, Long.class, sessionId, shelfId, 3, book, "MISPLACED");
        Long review = jdbc.queryForObject(sql, Long.class, sessionId, shelfId, 4, null, "REVIEW_REQUIRED");

        String url = "/api/scan-sessions/{id}/shelf-status";
        String group = "$.data.shelves['" + shelfId + "']";
        mockMvc.perform(get(url, sessionId).with(worker())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sessionId").value(sessionId))
                .andExpect(jsonPath("$.data.decisions.length()").value(1))
                .andExpect(jsonPath("$.data.decisions[0].bookId").value(book))
                .andExpect(jsonPath("$.data.decisions[0].decision").value("HOLD"))
                .andExpect(jsonPath("$.data.decisions[0].memo").doesNotExist())
                .andExpect(jsonPath(group + ".normalBookIds.length()").value(2))
                .andExpect(jsonPath(group + ".normalBookIds[0]").value(book))
                .andExpect(jsonPath(group + ".exceptions[0].observationId").value(misplaced))
                .andExpect(jsonPath(group + ".exceptions[0].bookId").value(book))
                .andExpect(jsonPath(group + ".exceptions[1].observationId").value(review))
                .andExpect(jsonPath(group + ".exceptions[1].analysisStatus").value("REVIEW_REQUIRED"));
        mockMvc.perform(get(url, Long.MAX_VALUE).with(worker())).andExpect(status().isNotFound());
        mockMvc.perform(get(url, sessionId)).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("평가별 폐기 조치는 미조치와 저장된 메모를 한 번에 확인한다")
    void lookupByEvaluation() throws Exception {
        Long id = candidate(sessionId, "90");
        String url = "/api/evaluations/{id}/disposal-decision";
        mockMvc.perform(get(url, id).with(worker())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.decision").value(org.hamcrest.Matchers.nullValue()));
        decide(id, "KEEP", "보존", librarian()).andExpect(status().isOk());
        mockMvc.perform(get(url, id).with(worker())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.decision.evaluationId").value(id))
                .andExpect(jsonPath("$.data.decision.memo").value("보존"));
        mockMvc.perform(get(url, id)).andExpect(status().isUnauthorized());
    }

    private Long session(String zone) {
        return jdbc.queryForObject("insert into scan_session (session_name, target_area, status, created_by, "
                + "created_at, updated_at) values ('폐기 조치 테스트', ?, 'COMPLETED', ?, now(), now()) "
                + "returning scan_session_id", Long.class, zone, userId);
    }

    private Long candidate(Long session, String score) {
        return evaluation(session, "BACKEND", "DISPOSAL_REVIEW", score);
    }

    private Long evaluation(Long session, String type, String status, String score) {
        seq++;
        Long bookId = jdbc.queryForObject("insert into book (registration_no, title, call_number_raw, "
                + "classification_no, book_symbol, current_shelf_id, lifecycle_status, loan_status, total_loan_count, "
                + "created_at, updated_at, version) values (?, ?, '005 가1', '005', '가1', ?, 'NORMAL', 'AVAILABLE', 0, "
                + "now(), now(), 0) returning book_id", Long.class, prefix + "-B" + seq, prefix + "-도서" + seq, shelfId);
        return jdbc.queryForObject("insert into book_evaluation (book_id, scan_session_id, evaluation_type, "
                + "model_version, final_score, candidate_status, evaluated_at) values (?, ?, ?, 'v1', ?, ?, now()) "
                + "returning evaluation_id", Long.class, bookId, session, type,
                score == null ? null : new BigDecimal(score), status);
    }

    private long audits(Long evaluationId, String action) {
        return jdbc.queryForObject("select count(*) from audit_log a join disposal_decision d on d.decision_id = "
                + "a.entity_id where a.entity_type = 'DISPOSAL_DECISION' and d.evaluation_id = ? and a.action = ?",
                Long.class, evaluationId, action);
    }

    private ResultActions decide(Long evaluationId, String decision, String memo, RequestPostProcessor auth)
            throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("decision", decision);
        body.put("memo", memo);
        return mockMvc.perform(put("/api/evaluations/{id}/disposal-decision", evaluationId).with(auth)
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)));
    }

    private RequestPostProcessor librarian() {
        return jwt().jwt(j -> j.subject(String.valueOf(userId))).authorities(new SimpleGrantedAuthority("ROLE_LIBRARIAN"));
    }

    private RequestPostProcessor worker() {
        return jwt().jwt(j -> j.subject(String.valueOf(userId)))
                .authorities(new SimpleGrantedAuthority("ROLE_STUDENT_WORKER"));
    }
}
