package com.__found.smart_library.domain.evaluation.jev;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.__found.smart_library.domain.evaluation.run.EvaluationRunRecovery;
import com.__found.smart_library.domain.user.entity.AppUser;
import com.__found.smart_library.domain.user.entity.UserRole;
import com.__found.smart_library.domain.user.repository.AppUserRepository;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 회차 확정 이후 자동 가치평가(비동기)와 상태 조회·재시도 흐름. 비동기 스레드가 커밋한 결과를 봐야 하므로 롤백 테스트를
 * 쓰지 않고, prefix 로 만든 데이터만 지운다. JEV 는 가짜 클라이언트이며 외부를 호출하지 않는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {"app.jev.api-key=test-key", "app.evaluation.auto-start=true",
        "spring.datasource.hikari.maximum-pool-size=6"})
class EvaluationRunFlowTest {

    @MockitoBean JevClient jevClient;
    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired AppUserRepository userRepository;
    @Autowired EvaluationRunRecovery recovery;

    private final String prefix = "TR" + UUID.randomUUID().toString().substring(0, 8);
    private Long userId;
    private Long shelfId;
    private final List<Long> sessionIds = new ArrayList<>();
    private final List<Long> bookIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        userId = userRepository.saveAndFlush(AppUser.builder()
                .email("run-" + UUID.randomUUID() + "@test.com").passwordHash("hash").name("사서")
                .role(UserRole.LIBRARIAN).build()).getId();
        shelfId = jdbc.queryForObject("insert into shelf (shelf_code, zone, floor_no, is_active, created_at, "
                + "updated_at) values (?, ?, 1, true, now(), now()) returning shelf_id", Long.class,
                prefix + "-S", prefix + "-Z");
    }

    @AfterEach
    void cleanUp() {
        for (Long sid : sessionIds) {
            jdbc.update("delete from evaluation_criterion_result where evaluation_id in "
                    + "(select evaluation_id from book_evaluation where scan_session_id = ?)", sid);
            jdbc.update("delete from disposal_decision where scan_session_id = ?", sid);
            jdbc.update("delete from book_evaluation where scan_session_id = ?", sid);
            jdbc.update("delete from composite_evaluation_run where scan_session_id = ?", sid);
            jdbc.update("delete from evaluation_run where scan_session_id = ?", sid);
            jdbc.update("delete from missing_candidate where scan_session_id = ?", sid);
            jdbc.update("delete from book_observation where scan_session_id = ?", sid);
            jdbc.update("delete from scan_session where scan_session_id = ?", sid);
        }
        jdbc.update("delete from audit_log where entity_type = 'BOOK' and entity_id = any (?)",
                (Object) bookIds.toArray(Long[]::new));
        jdbc.update("update book set current_shelf_id = null where registration_no like ?", prefix + "%");
        jdbc.update("delete from book where registration_no like ?", prefix + "%");
        jdbc.update("delete from shelf where zone like ?", prefix + "%");
        jdbc.update("delete from audit_log where actor_id = ?", userId);
        jdbc.update("delete from app_user where user_id = ?", userId);
    }

    @Test
    @DisplayName("확정 API 는 평가 완료를 기다리지 않고 응답하고, 이후 JEV -> 종합 평가가 자동 실행되어 진행 권수와 폐기 후보가 조회된다")
    void finalizeStartsEvaluationAutomatically() throws Exception {
        Long sid = session("REVIEW");
        Long a = book("A");
        Long b = book("B");
        observation(sid, 1, a, "NORMAL");
        observation(sid, 2, b, "NORMAL");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(jevClient.evaluate(any())).thenAnswer(invocation -> {
            entered.countDown();
            if (!release.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("테스트가 평가를 풀어 주지 않았습니다.");
            }
            return JevEvaluationApiTest.validResponse();
        });

        try {
            assertThat(status(sid).get("status").asString()).isEqualTo("NOT_STARTED");
            postTo("/api/scan-sessions/" + sid + "/finalize").andReturn();   // 평가가 JEV 에서 막혀 있어도 즉시 반환된다
            assertThat(scalar("select status from scan_session where scan_session_id = ?", sid)).isEqualTo("COMPLETED");
            assertThat(entered.await(10, TimeUnit.SECONDS)).as("확정 이후 JEV 자동 호출").isTrue();

            JsonNode running = status(sid);
            assertThat(running.get("sessionStatus").asString()).isEqualTo("COMPLETED");   // 회차는 COMPLETED, 평가는 진행 중
            assertThat(running.get("status").asString()).isIn("PENDING", "RUNNING");
            assertThat(running.get("stage").asString()).isEqualTo("JEV");
            assertThat(running.get("totalBooks").asInt()).isEqualTo(2);
            assertThat(running.get("processedBooks").asInt()).isZero();
        } finally {
            release.countDown();   // 검증이 실패해도 JEV 대기를 풀어 스레드가 남지 않게 한다
        }

        JsonNode done = awaitStatus(sid, n -> n.get("status").asString().equals("COMPLETED"));
        assertThat(done.get("totalBooks").asInt()).isEqualTo(2);
        assertThat(done.get("processedBooks").asInt()).isEqualTo(2);
        assertThat(done.get("jevSucceeded").asInt()).isEqualTo(2);
        assertThat(done.get("jevFailed").asInt()).isZero();
        assertThat(done.get("evaluatedBooks").asInt()).isEqualTo(2);
        assertThat(done.get("retryable").asBoolean()).isFalse();
        assertThat(done.get("completedAt").isNull()).isFalse();
        verify(jevClient, times(2)).evaluate(any());
        assertThat(count("select count(*) from book_evaluation where scan_session_id = ? and evaluation_type = 'BACKEND'",
                sid)).isEqualTo(2);
        assertThat(count("select count(*) from composite_evaluation_run where scan_session_id = ?", sid)).isEqualTo(1);
    }

    @Test
    @DisplayName("소재불명 후보(점검에서 발견되지 않은 도서)와 제적·폐기 조치된 도서는 평가 대상에서 빠지고, 오배치 도서는 포함된다")
    void targetsExcludeMissingAndDisposedBooks() throws Exception {
        Long sid = session("COMPLETED");
        Long normal = book("N");
        Long misplaced = book("M");
        Long missing = book("MISS");
        Long disposedStatus = book("D1");
        Long disposedDecision = book("D2");
        observation(sid, 1, normal, "NORMAL");
        observation(sid, 2, misplaced, "MISPLACED");
        observation(sid, 3, disposedStatus, "NORMAL");
        observation(sid, 4, disposedDecision, "NORMAL");
        jdbc.update("update book set lifecycle_status = 'DISPOSED' where book_id = ?", disposedStatus);
        // 다른 회차에서 폐기 조치(DISPOSE)된 도서
        Long other = session("COMPLETED");
        Long evalId = jdbc.queryForObject("insert into book_evaluation (book_id, scan_session_id, evaluation_type, "
                + "model_version, candidate_status, final_score, evaluated_at) "
                + "values (?, ?, 'BACKEND', 'default', 'DISPOSAL_REVIEW', 90, now()) "
                + "returning evaluation_id", Long.class, disposedDecision, other);
        jdbc.update("insert into disposal_decision (evaluation_id, scan_session_id, book_id, decision, decided_by, "
                + "decided_at, created_at, updated_at) values (?, ?, ?, 'DISPOSE', ?, now(), now(), now())",
                evalId, other, disposedDecision, userId);
        when(jevClient.evaluate(any())).thenReturn(JevEvaluationApiTest.validResponse());

        postRetry(sid).andReturn();
        JsonNode done = awaitStatus(sid, n -> n.get("status").asString().equals("COMPLETED"));

        assertThat(done.get("totalBooks").asInt()).isEqualTo(2);   // normal + misplaced
        verify(jevClient, times(2)).evaluate(any());
        assertThat(count("select count(*) from book_evaluation where scan_session_id = ? and evaluation_type = 'JEV' "
                + "and book_id in (?, ?)", sid, normal, misplaced)).isEqualTo(2);
        assertThat(count("select count(*) from book_evaluation where scan_session_id = ? and book_id in (?, ?, ?)",
                sid, missing, disposedStatus, disposedDecision)).isZero();
    }

    @Test
    @DisplayName("일부 JEV 실패는 종합 평가까지 진행해 PARTIALLY_FAILED 이고, 재시도하면 실패한 도서만 JEV 를 다시 호출해 COMPLETED 가 된다")
    void partialFailureThenRetryReusesSuccessfulResults() throws Exception {
        Long sid = session("COMPLETED");
        Long ok = book("OK");
        Long bad = book("BAD");
        observation(sid, 1, ok, "NORMAL");
        observation(sid, 2, bad, "NORMAL");
        JevResponse good = JevEvaluationApiTest.validResponse();
        when(jevClient.evaluate(any()))
                .thenReturn(good)   // ok(도서 ID 순 첫 번째)
                .thenThrow(new JevCallException("JEV 호출 실패", 500, false, null));

        postRetry(sid).andReturn();   // 이력이 없는 회차를 명시적으로 처음 평가
        JsonNode partial = awaitStatus(sid, n -> n.get("status").asString().equals("PARTIALLY_FAILED"));

        assertThat(partial.get("jevSucceeded").asInt()).isEqualTo(1);
        assertThat(partial.get("jevFailed").asInt()).isEqualTo(1);
        assertThat(partial.get("processedBooks").asInt()).isEqualTo(2);
        assertThat(partial.get("evaluatedBooks").asInt()).isEqualTo(2);   // 실패한 도서도 종합 단계에서 판정(불가)
        assertThat(partial.get("notEvaluable").asInt()).isEqualTo(1);
        assertThat(partial.get("retryable").asBoolean()).isTrue();
        assertThat(partial.get("failures")).hasSize(1);
        assertThat(partial.get("failures").get(0).get("bookId").asLong()).isEqualTo(bad);
        assertThat(scalar("select status from scan_session where scan_session_id = ?", sid)).isEqualTo("COMPLETED");

        org.mockito.Mockito.reset(jevClient);
        org.mockito.Mockito.doReturn(good).when(jevClient).evaluate(any());
        postRetry(sid).andReturn();
        JsonNode done = awaitStatus(sid, n -> n.get("status").asString().equals("COMPLETED")
                && n.get("completedAt") != null && !n.get("completedAt").isNull());

        verify(jevClient, times(1)).evaluate(any());   // 성공한 도서는 재호출하지 않는다
        assertThat(done.get("jevSucceeded").asInt()).isEqualTo(2);
        assertThat(done.get("jevFailed").asInt()).isZero();
        assertThat(done.get("notEvaluable").asInt()).isZero();
        assertThat(count("select count(*) from book_evaluation where scan_session_id = ? and evaluation_type = 'JEV'",
                sid)).isEqualTo(2);
        assertError(postRetry(sid), 409, "EVAL_008");   // 완료된 평가는 재시도할 수 없다
    }

    @Test
    @DisplayName("종합 평가 전에 오류가 나면 FAILED 이고 회차 확정 상태는 그대로이며, 재시도하면 성공한 JEV 결과를 재사용한다")
    void failedRunKeepsSessionCompletedAndRetryReuses() throws Exception {
        Long sid = session("COMPLETED");
        observation(sid, 1, book("A"), "NORMAL");
        when(jevClient.evaluate(any())).thenThrow(new IllegalStateException("예상하지 못한 오류"));

        postRetry(sid).andReturn();
        JsonNode failed = awaitStatus(sid, n -> n.get("status").asString().equals("FAILED"));

        assertThat(failed.get("retryable").asBoolean()).isTrue();
        assertThat(failed.get("errorMessage").isNull()).isFalse();
        assertThat(scalar("select status from scan_session where scan_session_id = ?", sid)).isEqualTo("COMPLETED");

        // JEV 결과는 이미 저장돼 있고 종합 평가만 실패했던 경우를 흉내 낸다: 재시도는 JEV 를 호출하지 않는다.
        org.mockito.Mockito.reset(jevClient);
        jdbc.update("insert into book_evaluation (book_id, scan_session_id, evaluation_type, model_version, "
                + "candidate_status, evaluated_at) select book_id, scan_session_id, 'JEV', "
                + "'m', 'UNDECIDED', now() from book_observation where scan_session_id = ?", sid);
        postRetry(sid).andReturn();
        awaitStatus(sid, n -> n.get("status").asString().equals("COMPLETED"));
        verify(jevClient, never()).evaluate(any());
    }

    @Test
    @DisplayName("평가 대상이 0권인 회차도 실행하면 NOT_STARTED 와 구분되는 COMPLETED(0권)이 된다")
    void zeroBooksCompletes() throws Exception {
        Long sid = session("COMPLETED");

        assertThat(status(sid).get("status").asString()).isEqualTo("NOT_STARTED");
        postRetry(sid).andReturn();
        JsonNode done = awaitStatus(sid, n -> n.get("status").asString().equals("COMPLETED"));

        assertThat(done.get("totalBooks").asInt()).isZero();
        assertThat(done.get("evaluatedBooks").asInt()).isZero();
        verify(jevClient, never()).evaluate(any());
    }

    @Test
    @DisplayName("확정되지 않은 회차는 재시도(평가 시작)할 수 없고 상태 조회는 NOT_STARTED 이다")
    void unfinalizedSessionCannotEvaluate() throws Exception {
        Long sid = session("REVIEW");

        assertError(postRetry(sid), 409, "EVAL_005");
        JsonNode status = status(sid);
        assertThat(status.get("status").asString()).isEqualTo("NOT_STARTED");
        assertThat(status.get("retryable").asBoolean()).isFalse();
        verify(jevClient, never()).evaluate(any());
    }

    @Test
    @DisplayName("진행 중인 평가가 있으면 재시도와 기존 동기 평가 API 가 모두 409 이고 JEV 를 호출하지 않는다")
    void activeRunBlocksDuplicates() throws Exception {
        Long sid = session("COMPLETED");
        observation(sid, 1, book("A"), "NORMAL");
        jdbc.update("insert into evaluation_run (scan_session_id, status, stage, started_at, created_at, updated_at) "
                + "values (?, 'RUNNING', 'JEV', now(), now(), now())", sid);

        assertError(postRetry(sid), 409, "EVAL_007");
        assertError(mockMvc.perform(post("/api/scan-sessions/" + sid + "/jev-evaluations").with(librarian())),
                409, "EVAL_007");
        assertError(mockMvc.perform(post("/api/scan-sessions/" + sid + "/evaluations").with(librarian())),
                409, "EVAL_007");
        assertThat(count("select count(*) from evaluation_run where scan_session_id = ?", sid)).isEqualTo(1);
        verify(jevClient, never()).evaluate(any());
        // DB 유니크 인덱스도 진행 중 실행을 하나로 제한한다.
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.dao.DuplicateKeyException.class,
                () -> jdbc.update("insert into evaluation_run (scan_session_id, status, created_at, updated_at) "
                        + "values (?, 'PENDING', now(), now())", sid));
    }

    @Test
    @DisplayName("서버 재시작 시 진행 중이던 평가는 재시도 가능한 FAILED 가 된다")
    void interruptedRunBecomesFailed() throws Exception {
        Long sid = session("COMPLETED");
        jdbc.update("insert into evaluation_run (scan_session_id, status, stage, started_at, created_at, updated_at) "
                + "values (?, 'RUNNING', 'JEV', now(), now(), now())", sid);

        recovery.failInterruptedRuns();

        JsonNode status = status(sid);
        assertThat(status.get("status").asString()).isEqualTo("FAILED");
        assertThat(status.get("retryable").asBoolean()).isTrue();
        assertThat(status.get("errorMessage").asString()).contains("재시작");
    }

    // ---- helpers ----

    private JsonNode awaitStatus(Long sid, Predicate<JsonNode> done) {
        JsonNode[] last = new JsonNode[1];
        Awaitility.await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(100)).until(() -> {
            last[0] = status(sid);
            return done.test(last[0]);
        });
        return last[0];
    }

    private JsonNode status(Long sid) throws Exception {
        return objectMapper.readTree(mockMvc.perform(get("/api/scan-sessions/" + sid + "/evaluation-status")
                .with(librarian())).andReturn().getResponse().getContentAsString()).get("data");
    }

    private ResultActions postRetry(Long sid) throws Exception {
        return mockMvc.perform(post("/api/scan-sessions/" + sid + "/evaluations/retry").with(librarian()));
    }

    private ResultActions postTo(String url) throws Exception {
        return mockMvc.perform(post(url).with(librarian()));
    }

    private void assertError(ResultActions result, int httpStatus, String code) throws Exception {
        var response = result.andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(httpStatus);
        assertThat(objectMapper.readTree(response.getContentAsString()).get("code").asString()).isEqualTo(code);
    }

    private RequestPostProcessor librarian() {
        return jwt().jwt(j -> j.subject(String.valueOf(userId)))
                .authorities(new SimpleGrantedAuthority("ROLE_LIBRARIAN"));
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    private String scalar(String sql, Object... args) {
        return jdbc.queryForObject(sql, String.class, args);
    }

    private Long session(String status) {
        Long sid = jdbc.queryForObject("insert into scan_session (session_name, target_area, status, created_by, "
                + "created_at, updated_at) values ('평가 실행 테스트', ?, ?, ?, now(), now()) returning scan_session_id",
                Long.class, prefix + "-Z", status, userId);
        sessionIds.add(sid);
        return sid;
    }

    private Long book(String suffix) {
        Long id = jdbc.queryForObject("insert into book (registration_no, title, call_number_raw, classification_no, "
                + "book_symbol, lifecycle_status, loan_status, total_loan_count, version, created_at, updated_at) "
                + "values (?, ?, '005.74 김12ㄷ', '005.74', '김12ㄷ', 'NORMAL', 'AVAILABLE', 0, 0, now(), now()) "
                + "returning book_id", Long.class, prefix + "-" + suffix, prefix + "-" + suffix);
        bookIds.add(id);
        return id;
    }

    private void observation(Long sid, int order, Long bookId, String analysisStatus) {
        jdbc.update("insert into book_observation (scan_session_id, book_id, detected_shelf_id, detected_label_raw, "
                + "detected_order, analysis_status, received_at) values (?, ?, ?, ?, ?, ?, now())",
                sid, bookId, shelfId, "라벨-" + order, order, analysisStatus);
    }
}
