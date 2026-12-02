package com.__found.smart_library.domain.evaluation.jev;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.__found.smart_library.domain.evaluation.run.EvaluationRunExecutor;
import com.__found.smart_library.domain.user.entity.AppUser;
import com.__found.smart_library.domain.user.entity.UserRole;
import com.__found.smart_library.domain.user.repository.AppUserRepository;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 비동기 작업 제출이 실패해도 회차 확정은 유지되고, 평가는 PENDING 으로 방치되지 않고 재시도 가능한 FAILED 가 된다. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {"app.jev.api-key=test-key", "app.evaluation.auto-start=true"})
class EvaluationRunSubmitFailureTest {

    @MockitoBean EvaluationRunExecutor executor;
    @MockitoBean JevClient jevClient;
    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired AppUserRepository userRepository;

    private final String prefix = "TS" + UUID.randomUUID().toString().substring(0, 8);
    private Long userId;
    private Long sessionId;
    private Long bookId;

    @BeforeEach
    void setUp() {
        userId = userRepository.saveAndFlush(AppUser.builder().email("submit-" + UUID.randomUUID() + "@test.com")
                .passwordHash("hash").name("사서").role(UserRole.LIBRARIAN).build()).getId();
        Long shelfId = jdbc.queryForObject("insert into shelf (shelf_code, zone, floor_no, is_active, created_at, "
                + "updated_at) values (?, ?, 1, true, now(), now()) returning shelf_id", Long.class,
                prefix + "-S", prefix + "-Z");
        sessionId = jdbc.queryForObject("insert into scan_session (session_name, target_area, status, created_by, "
                + "created_at, updated_at) values ('제출 실패', ?, 'REVIEW', ?, now(), now()) "
                + "returning scan_session_id", Long.class, prefix + "-Z", userId);
        bookId = jdbc.queryForObject("insert into book (registration_no, title, call_number_raw, classification_no, "
                + "book_symbol, lifecycle_status, loan_status, total_loan_count, version, created_at, updated_at) "
                + "values (?, 't', 'x', 'x', 'x', 'NORMAL', 'AVAILABLE', 0, 0, now(), now()) returning book_id",
                Long.class, prefix + "-B");
        jdbc.update("insert into book_observation (scan_session_id, book_id, detected_shelf_id, detected_order, "
                + "analysis_status, received_at) values (?, ?, ?, 1, 'NORMAL', now())", sessionId, bookId, shelfId);
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("delete from evaluation_run where scan_session_id = ?", sessionId);
        jdbc.update("delete from missing_candidate where scan_session_id = ?", sessionId);
        jdbc.update("delete from book_observation where scan_session_id = ?", sessionId);
        jdbc.update("delete from scan_session where scan_session_id = ?", sessionId);
        jdbc.update("delete from audit_log where entity_type = 'BOOK' and entity_id = ?", bookId);
        jdbc.update("update book set current_shelf_id = null where book_id = ?", bookId);
        jdbc.update("delete from book where book_id = ?", bookId);
        jdbc.update("delete from shelf where zone like ?", prefix + "%");
        jdbc.update("delete from audit_log where actor_id = ?", userId);
        jdbc.update("delete from app_user where user_id = ?", userId);
    }

    @Test
    @DisplayName("작업 제출이 실패해도 확정은 성공하고 평가는 FAILED(재시도 가능)로 남으며 재시도할 수 있다")
    void submitFailureKeepsFinalizeAndAllowsRetry() throws Exception {
        doThrow(new TaskRejectedException("queue full")).when(executor).execute(any());

        mockMvc.perform(post("/api/scan-sessions/" + sessionId + "/finalize").with(librarian()))
                .andExpect(status().isOk());   // 제출 실패가 확정 응답에 영향을 주지 않는다

        assertThat(jdbc.queryForObject("select status from scan_session where scan_session_id = ?", String.class,
                sessionId)).isEqualTo("COMPLETED");
        JsonNode failed = evaluationStatus();
        assertThat(failed.get("status").asString()).isEqualTo("FAILED");
        assertThat(failed.get("retryable").asBoolean()).isTrue();
        assertThat(failed.get("errorMessage").asString()).contains("재시도");

        org.mockito.Mockito.reset(executor);   // 이번에는 제출 성공(실행은 목이라 PENDING 으로 남는다)
        mockMvc.perform(post("/api/scan-sessions/" + sessionId + "/evaluations/retry").with(librarian()))
                .andExpect(status().isAccepted());   // PENDING 이 남아 재시도가 막히지 않았다
        assertThat(evaluationStatus().get("status").asString()).isEqualTo("PENDING");
    }

    private JsonNode evaluationStatus() throws Exception {
        return objectMapper.readTree(mockMvc.perform(get("/api/scan-sessions/" + sessionId + "/evaluation-status")
                .with(librarian())).andReturn().getResponse().getContentAsString()).get("data");
    }

    private RequestPostProcessor librarian() {
        return jwt().jwt(j -> j.subject(String.valueOf(userId)))
                .authorities(new SimpleGrantedAuthority("ROLE_LIBRARIAN"));
    }
}
