package com.__found.smart_library.domain.disposal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.__found.smart_library.domain.user.entity.AppUser;
import com.__found.smart_library.domain.user.entity.UserRole;
import com.__found.smart_library.domain.user.repository.AppUserRepository;
import java.math.BigDecimal;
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

/** 폐기 조치는 가치평가가 완료된 회차에서만 저장하고, 조치가 저장된 회차는 재평가하지 않는다(롤백 테스트). */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class DisposalRunGateTest {

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired AppUserRepository userRepository;
    @Autowired com.__found.smart_library.domain.evaluation.composite.CompositeEvaluationService compositeService;

    private final String prefix = "DG" + UUID.randomUUID().toString().substring(0, 8);
    private Long userId;
    private Long shelfId;
    private int seq;

    @BeforeEach
    void setUp() {
        userId = userRepository.saveAndFlush(AppUser.builder().email(prefix + "@test.com").passwordHash("hash")
                .name("사서").role(UserRole.LIBRARIAN).build()).getId();
        shelfId = jdbc.queryForObject("insert into shelf (shelf_code, zone, floor_no, is_active, created_at, "
                + "updated_at) values (?, ?, 3, true, now(), now()) returning shelf_id", Long.class, prefix + "-S",
                prefix + "-Z");
    }

    @Test
    @DisplayName("평가가 PENDING·RUNNING·PARTIALLY_FAILED·FAILED 이면 폐기 조치를 저장할 수 없다(409 DISPOSAL_002)")
    void blockedUnlessCompleted() throws Exception {
        for (String runStatus : new String[] {"PENDING", "RUNNING", "PARTIALLY_FAILED", "FAILED"}) {
            Long sid = session();
            Long evaluationId = candidate(sid);
            run(sid, runStatus);

            decide(evaluationId).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("DISPOSAL_002"));

            assertThat(count("select count(*) from disposal_decision where evaluation_id = ?", evaluationId))
                    .as(runStatus).isZero();
        }
    }

    @Test
    @DisplayName("평가가 COMPLETED 이면 조치를 저장하고, 실행 이력이 없는 과거 평가 회차도 그대로 저장할 수 있다")
    void allowedWhenCompletedOrLegacy() throws Exception {
        Long completed = session();
        Long a = candidate(completed);
        run(completed, "COMPLETED");
        decide(a).andExpect(status().isOk()).andExpect(jsonPath("$.data.decision").value("DISPOSE"));

        Long legacy = session();   // 자동 평가 도입 이전: 평가 결과만 있고 실행 이력은 없다
        Long b = candidate(legacy);
        decide(b).andExpect(status().isOk());

        assertThat(count("select count(*) from disposal_decision where evaluation_id in (?, ?)", a, b)).isEqualTo(2);
    }

    @Test
    @DisplayName("폐기 조치가 저장된 회차는 종합 평가 재실행과 재시도가 409(EVAL_009)이고 평가 결과는 그대로이다")
    void reevaluationBlockedAfterDisposal() throws Exception {
        Long completed = session();
        Long evaluationId = candidate(completed);
        run(completed, "COMPLETED");
        decide(evaluationId).andExpect(status().isOk());

        mockMvc.perform(post("/api/scan-sessions/" + completed + "/evaluations").with(librarian()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EVAL_009"));

        Long legacy = session();   // 실행 이력 없이 조치가 저장된 과거 회차
        Long legacyEvaluation = candidate(legacy);
        decide(legacyEvaluation).andExpect(status().isOk());
        mockMvc.perform(post("/api/scan-sessions/" + legacy + "/evaluations/retry").with(librarian()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EVAL_009"));

        assertThat(count("select count(*) from evaluation_run where scan_session_id = ?", legacy)).isZero();
        assertThat(jdbc.queryForObject("select candidate_status from book_evaluation where evaluation_id = ?",
                String.class, evaluationId)).isEqualTo("DISPOSAL_REVIEW");
        assertThat(jdbc.queryForObject("select final_score from book_evaluation where evaluation_id = ?",
                BigDecimal.class, evaluationId)).isEqualByComparingTo("88.5");
    }

    @Test
    @DisplayName("컨트롤러 사전 검사를 거치지 않아도 종합 평가는 락 안에서 폐기 조치를 다시 확인해 거부한다")
    void compositeRechecksInsideLock() throws Exception {
        Long sid = session();
        Long evaluationId = candidate(sid);
        run(sid, "COMPLETED");
        decide(evaluationId).andExpect(status().isOk());

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> compositeService.evaluateSession(sid, userId))
                .isInstanceOf(com.__found.smart_library.global.exception.BusinessException.class)
                .hasMessageContaining("폐기 조치가 저장된 회차");
        assertThat(count("select count(*) from composite_evaluation_run where scan_session_id = ?", sid)).isZero();
        assertThat(jdbc.queryForObject("select final_score from book_evaluation where evaluation_id = ?",
                BigDecimal.class, evaluationId)).isEqualByComparingTo("88.5");
    }

    @Test
    @DisplayName("평가 상태가 완료가 아니어도 기존 조치와 평가 결과 조회는 그대로 된다")
    void queriesStillWork() throws Exception {
        Long sid = session();
        Long evaluationId = candidate(sid);
        decide(evaluationId).andExpect(status().isOk());
        run(sid, "FAILED");

        mockMvc.perform(get("/api/disposal-decisions").with(librarian()).param("zone", prefix + "-Z"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1));
        mockMvc.perform(get("/api/scan-sessions/" + sid + "/evaluations").with(librarian()))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/scan-sessions/" + sid + "/disposal-candidates").with(librarian()))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/scan-sessions/" + sid + "/evaluation-status").with(librarian()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("FAILED"));
    }

    private ResultActions decide(Long evaluationId) throws Exception {
        return mockMvc.perform(put("/api/evaluations/" + evaluationId + "/disposal-decision").with(librarian())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("decision", "DISPOSE"))));
    }

    private RequestPostProcessor librarian() {
        return jwt().jwt(j -> j.subject(String.valueOf(userId)))
                .authorities(new SimpleGrantedAuthority("ROLE_LIBRARIAN"));
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    private Long session() {
        return jdbc.queryForObject("insert into scan_session (session_name, target_area, status, created_by, "
                + "created_at, updated_at) values ('조치 제한 테스트', ?, 'COMPLETED', ?, now(), now()) "
                + "returning scan_session_id", Long.class, prefix + "-Z", userId);
    }

    private void run(Long sid, String status) {
        jdbc.update("insert into evaluation_run (scan_session_id, status, created_at, updated_at) "
                + "values (?, ?, now(), now())", sid, status);
    }

    private Long candidate(Long sid) {
        seq++;
        Long bookId = jdbc.queryForObject("insert into book (registration_no, title, call_number_raw, "
                + "classification_no, book_symbol, current_shelf_id, lifecycle_status, loan_status, total_loan_count, "
                + "created_at, updated_at, version) values (?, ?, '005 가1', '005', '가1', ?, 'NORMAL', 'AVAILABLE', 0, "
                + "now(), now(), 0) returning book_id", Long.class, prefix + "-B" + seq, prefix + "-도서" + seq, shelfId);
        return jdbc.queryForObject("insert into book_evaluation (book_id, scan_session_id, evaluation_type, "
                + "model_version, final_score, candidate_status, evaluated_at) values (?, ?, 'BACKEND', 'v1', 88.5, "
                + "'DISPOSAL_REVIEW', now()) returning evaluation_id", Long.class, bookId, sid);
    }
}
