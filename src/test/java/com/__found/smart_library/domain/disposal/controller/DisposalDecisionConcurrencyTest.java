package com.__found.smart_library.domain.disposal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.__found.smart_library.domain.evaluation.composite.CompositeEvaluationService;
import com.__found.smart_library.domain.user.entity.AppUser;
import com.__found.smart_library.domain.user.entity.UserRole;
import com.__found.smart_library.domain.user.repository.AppUserRepository;
import com.__found.smart_library.global.lock.PostgresAdvisoryLock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * 같은 후보에 조치를 동시에 저장해도 조치가 1건이고 이력이 이어지는지 검증한다. 실제 커밋이 필요해
 * 롤백 테스트를 쓰지 않으며 prefix 로 만든 데이터만 지운다.
 */
@SpringBootTest
@AutoConfigureMockMvc
class DisposalDecisionConcurrencyTest {

    private static final List<String> DECISIONS = List.of("DISPOSE", "KEEP", "HOLD");

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired AppUserRepository userRepository;
    @Autowired PostgresAdvisoryLock advisoryLock;
    @Autowired TransactionTemplate transactionTemplate;

    private final String prefix = "DC" + UUID.randomUUID().toString().substring(0, 8);
    private Long userId;
    private Long sessionId;
    private Long evaluationId;
    private boolean requestThreadsStillRunning;

    @BeforeEach
    void setUp() {
        userId = userRepository.saveAndFlush(AppUser.builder().email(prefix + "@test.com").passwordHash("hash")
                .name("사서").role(UserRole.LIBRARIAN).build()).getId();
        sessionId = jdbc.queryForObject("insert into scan_session (session_name, target_area, status, "
                + "created_by, created_at, updated_at) values ('동시성', ?, 'COMPLETED', ?, now(), now()) "
                + "returning scan_session_id", Long.class, prefix + "-Z", userId);
        Long bookId = jdbc.queryForObject("insert into book (registration_no, title, call_number_raw, "
                + "classification_no, book_symbol, lifecycle_status, loan_status, total_loan_count, created_at, "
                + "updated_at, version) values (?, '동시성 도서', '005 가1', '005', '가1', 'NORMAL', 'AVAILABLE', 0, "
                + "now(), now(), 0) returning book_id", Long.class, prefix + "-B");
        evaluationId = jdbc.queryForObject("insert into book_evaluation (book_id, scan_session_id, evaluation_type, "
                + "model_version, final_score, candidate_status, evaluated_at) values (?, ?, 'BACKEND', 'v1', 80, "
                + "'DISPOSAL_REVIEW', now()) returning evaluation_id", Long.class, bookId, sessionId);
    }

    @AfterEach
    void cleanUp() {
        if (requestThreadsStillRunning) {
            throw new IllegalStateException("요청 스레드가 종료되지 않아 DB 정리를 건너뜁니다. 잔여 데이터 prefix=" + prefix);
        }
        jdbc.update("delete from audit_log where entity_type = 'DISPOSAL_DECISION' and entity_id in "
                + "(select decision_id from disposal_decision where evaluation_id = ?)", evaluationId);
        jdbc.update("delete from disposal_decision where evaluation_id = ?", evaluationId);
        jdbc.update("delete from book_evaluation where evaluation_id = ?", evaluationId);
        jdbc.update("delete from scan_session where target_area = ?", prefix + "-Z");
        jdbc.update("delete from book where registration_no = ?", prefix + "-B");
        jdbc.update("delete from app_user where user_id = ?", userId);
        assertThat(jdbc.queryForObject("select count(*) from app_user where user_id = ?", Long.class, userId)).isZero();
    }

    @Test
    @DisplayName("처음 저장을 동시에 해도 조치는 1건이고, 성공한 요청만 이력이 남으며 이력이 이어진다")
    void decide_concurrently_singleRowAndChainedAudit() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(DECISIONS.size());
        CountDownLatch ready = new CountDownLatch(DECISIONS.size());
        CountDownLatch start = new CountDownLatch(1);
        List<Integer> statuses = new ArrayList<>();
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (String decision : DECISIONS) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return request(decision);
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<Integer> f : futures) {
                statuses.add(f.get(30, TimeUnit.SECONDS));
            }
        } finally {
            requestThreadsStillRunning = !shutdownAndAwait(pool);
        }

        // 충돌한 요청은 409(먼저 만든 행과 충돌하거나 버전 충돌), 서버 오류는 없다.
        assertThat(statuses).allMatch(s -> s == 200 || s == 409).contains(200);
        assertThat(jdbc.queryForObject("select count(*) from disposal_decision where evaluation_id = ?", Long.class,
                evaluationId)).isEqualTo(1);
        List<Map<String, Object>> audits = jdbc.queryForList("select a.action, a.before_data::text as b, "
                + "a.after_data::text as a from audit_log a join disposal_decision d on d.decision_id = a.entity_id "
                + "where a.entity_type = 'DISPOSAL_DECISION' and d.evaluation_id = ? order by a.audit_log_id",
                evaluationId);
        assertThat(audits).hasSize((int) statuses.stream().filter(s -> s == 200).count());
        assertThat(audits.get(0).get("action")).isEqualTo("CREATE");
        for (int i = 1; i < audits.size(); i++) {
            assertThat(audits.get(i).get("b")).isEqualTo(audits.get(i - 1).get("a"));
        }
        String last = audits.get(audits.size() - 1).get("a").toString();
        String saved = jdbc.queryForObject("select decision from disposal_decision where evaluation_id = ?",
                String.class, evaluationId);
        assertThat(last).contains("\"" + saved + "\"");
    }

    @Test
    @DisplayName("종합 평가가 먼저 후보에서 빼고 커밋하면 조치 저장은 DISPOSAL_001 이고 조치·이력을 남기지 않는다")
    void decide_afterCompositeEvaluationDropsCandidate_rejected() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            // 종합 평가 재실행처럼 회차 락을 잡고 이 후보를 KEEP 으로 바꾼 뒤, 신호를 받을 때까지 커밋하지 않는다.
            Future<?> composite = pool.submit(() -> transactionTemplate.executeWithoutResult(status -> {
                advisoryLock.lock(CompositeEvaluationService.COMPOSITE_LOCK_NAMESPACE, String.valueOf(sessionId));
                jdbc.update("update book_evaluation set candidate_status = 'KEEP', final_score = 30 "
                        + "where evaluation_id = ?", evaluationId);
                locked.countDown();
                try {
                    assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

            // 아직 커밋 전이라 후보 상태는 DISPOSAL_REVIEW 로 보이지만, 조치 저장은 회차 락에서 기다려야 한다.
            Future<MvcResult> decide = pool.submit(() -> perform("DISPOSE"));
            awaitAdvisoryLockWaiter();
            assertThat(decide.isDone()).isFalse();

            release.countDown();
            composite.get(30, TimeUnit.SECONDS);
            MvcResult result = decide.get(30, TimeUnit.SECONDS);

            assertThat(result.getResponse().getStatus()).isEqualTo(409);
            assertThat(result.getResponse().getContentAsString()).contains("DISPOSAL_001");
        } finally {
            release.countDown();
            requestThreadsStillRunning = !shutdownAndAwait(pool);
        }
        assertThat(jdbc.queryForObject("select count(*) from disposal_decision where evaluation_id = ?", Long.class,
                evaluationId)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from audit_log where entity_type = 'DISPOSAL_DECISION' "
                + "and actor_id = ?", Long.class, userId)).isZero();
    }

    /** 다른 세션이 Advisory Lock 을 기다리는 상태가 될 때까지 기다린다. */
    private void awaitAdvisoryLockWaiter() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            Long waiting = jdbc.queryForObject("select count(*) from pg_locks where locktype = 'advisory' "
                    + "and not granted and classid = ?", Long.class, CompositeEvaluationService.COMPOSITE_LOCK_NAMESPACE);
            if (waiting != null && waiting > 0) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("조치 저장 요청이 회차 락을 기다리지 않습니다.");
    }

    private boolean shutdownAndAwait(ExecutorService pool) {
        pool.shutdownNow();
        try {
            return pool.awaitTermination(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private int request(String decision) throws Exception {
        return perform(decision).getResponse().getStatus();
    }

    private MvcResult perform(String decision) throws Exception {
        return mockMvc.perform(put("/api/evaluations/" + evaluationId + "/disposal-decision")
                        .with(jwt().jwt(j -> j.subject(String.valueOf(userId)))
                                .authorities(new SimpleGrantedAuthority("ROLE_LIBRARIAN")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("decision", decision))))
                .andReturn();
    }
}
