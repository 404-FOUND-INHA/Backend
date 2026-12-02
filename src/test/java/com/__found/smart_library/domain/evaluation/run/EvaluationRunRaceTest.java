package com.__found.smart_library.domain.evaluation.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.__found.smart_library.domain.evaluation.composite.CompositeEvaluationService;
import com.__found.smart_library.domain.evaluation.jev.JevClient;
import com.__found.smart_library.domain.evaluation.jev.JevEvaluationService;
import com.__found.smart_library.domain.user.entity.AppUser;
import com.__found.smart_library.domain.user.entity.UserRole;
import com.__found.smart_library.domain.user.repository.AppUserRepository;
import com.__found.smart_library.global.exception.BusinessException;
import com.__found.smart_library.global.exception.ErrorCode;
import com.__found.smart_library.global.lock.PostgresAdvisoryLock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 동기 평가와 재시도의 경합, 멈춘 평가의 자동 정리. 락과 커밋 순서가 핵심이라 롤백 테스트를 쓰지 않고 실제로 커밋한다
 * (prefix 로 만든 데이터만 지운다). 평가 실행기와 JEV 는 가짜라 외부를 호출하지 않는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {"app.jev.api-key=test-key", "app.evaluation.auto-start=false",
        "spring.datasource.hikari.maximum-pool-size=6"})
class EvaluationRunRaceTest {

    @MockitoBean EvaluationRunExecutor executor;
    @MockitoBean JevClient jevClient;
    @Autowired MockMvc mockMvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired AppUserRepository userRepository;
    @Autowired EvaluationRunRepository runRepository;
    @Autowired CompositeEvaluationService compositeService;
    @Autowired PostgresAdvisoryLock advisoryLock;
    @Autowired PlatformTransactionManager txManager;
    @Autowired EvaluationRunReaper reaper;
    @Autowired EvaluationRunTracker tracker;
    @Autowired EvaluationRunService runService;
    @Autowired JevEvaluationService jevService;

    private final String prefix = "TX" + UUID.randomUUID().toString().substring(0, 8);
    private Long userId;
    private final List<Long> sessionIds = new ArrayList<>();
    private ExecutorService pool;

    @BeforeEach
    void setUp() {
        userId = userRepository.saveAndFlush(AppUser.builder().email("race-" + UUID.randomUUID() + "@test.com")
                .passwordHash("hash").name("사서").role(UserRole.LIBRARIAN).build()).getId();
        pool = Executors.newSingleThreadExecutor();
    }

    @AfterEach
    void cleanUp() throws InterruptedException {
        pool.shutdownNow();
        assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).as("요청 스레드 종료").isTrue();
        for (Long sid : sessionIds) {
            jdbc.update("delete from composite_evaluation_run where scan_session_id = ?", sid);
            jdbc.update("delete from evaluation_run where scan_session_id = ?", sid);
            jdbc.update("delete from scan_session where scan_session_id = ?", sid);
        }
        jdbc.update("delete from audit_log where actor_id = ?", userId);
        jdbc.update("delete from app_user where user_id = ?", userId);
    }

    @Test
    @DisplayName("동기 종합 평가가 컨트롤러 검사를 통과한 뒤 락을 기다리는 사이 재시도가 커밋되면 EVAL_007 로 거부한다")
    void syncCompositeRejectedWhenRetryCommitsWhileWaitingForLock() throws Exception {
        Long sid = session();
        Future<?> sync;
        TransactionTemplate tx = new TransactionTemplate(txManager);
        Future<?>[] holder = new Future<?>[1];
        tx.executeWithoutResult(s -> {
            // 재시도처럼 회차 락을 잡고 PENDING 실행을 저장하는 중이다(아직 커밋 전).
            advisoryLock.lock(CompositeEvaluationService.COMPOSITE_LOCK_NAMESPACE, String.valueOf(sid));
            holder[0] = pool.submit(() -> compositeService.evaluateSession(sid, userId));
            Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject(
                    "select count(*) from pg_locks where locktype = 'advisory' and not granted", Long.class) >= 1);
            runRepository.saveAndFlush(EvaluationRun.pending(sid, userId));
        });
        sync = holder[0];

        ExecutionException e = org.junit.jupiter.api.Assertions.assertThrows(ExecutionException.class,
                () -> sync.get(10, TimeUnit.SECONDS));
        assertThat(e.getCause()).isInstanceOf(BusinessException.class);
        assertThat(((BusinessException) e.getCause()).getErrorCode()).isEqualTo(ErrorCode.EVALUATION_RUN_IN_PROGRESS);
        assertThat(count("select count(*) from composite_evaluation_run where scan_session_id = ?", sid)).isZero();
    }

    @Test
    @DisplayName("동기 JEV 가 활성 실행 검사 전에 락을 기다리는 사이 재시도가 커밋되면 EVAL_007 로 거부하고 선점을 남기지 않는다")
    void syncJevRejectedWhenRetryCommitsWhileWaitingForLock() throws Exception {
        Long sid = session();
        Future<?>[] holder = new Future<?>[1];
        new TransactionTemplate(txManager).executeWithoutResult(s -> {
            advisoryLock.lock(CompositeEvaluationService.COMPOSITE_LOCK_NAMESPACE, String.valueOf(sid));
            holder[0] = pool.submit(() -> runService.claimSyncJev(sid));
            Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject(
                    "select count(*) from pg_locks where locktype = 'advisory' and not granted", Long.class) >= 1);
            runRepository.saveAndFlush(EvaluationRun.pending(sid, userId));
        });

        ExecutionException e = org.junit.jupiter.api.Assertions.assertThrows(ExecutionException.class,
                () -> holder[0].get(10, TimeUnit.SECONDS));
        assertThat(((BusinessException) e.getCause()).getErrorCode()).isEqualTo(ErrorCode.EVALUATION_RUN_IN_PROGRESS);
        assertThat(jevService.isRunning(sid)).isFalse();
    }

    @Test
    @DisplayName("회차 확정이 커밋되기 전에는 동기 JEV 가 선점하지 못하고, 확정이 커밋되면 자동 평가 실행 때문에 EVAL_007 로 거부된다")
    void syncJevCannotClaimBeforeFinalizeCommits() throws Exception {
        Long sid = session();
        jdbc.update("update scan_session set status = 'REVIEW' where scan_session_id = ?", sid);
        Future<?>[] holder = new Future<?>[1];
        new TransactionTemplate(txManager).executeWithoutResult(s -> {
            // 회차 확정 트랜잭션: 상태 변경과 자동 평가 등록(PENDING)이 함께 커밋된다.
            jdbc.update("update scan_session set status = 'COMPLETED' where scan_session_id = ?", sid);
            runRepository.saveAndFlush(EvaluationRun.pending(sid, userId));
            holder[0] = pool.submit(() -> runService.claimSyncJev(sid));
            ExecutionException e = org.junit.jupiter.api.Assertions.assertThrows(ExecutionException.class,
                    () -> holder[0].get(10, TimeUnit.SECONDS));
            assertThat(((BusinessException) e.getCause()).getErrorCode())
                    .isEqualTo(ErrorCode.JEV_SESSION_NOT_COMPLETED);
            assertThat(jevService.isRunning(sid)).isFalse();
        });

        BusinessException e = org.junit.jupiter.api.Assertions.assertThrows(BusinessException.class,
                () -> runService.claimSyncJev(sid));
        assertThat(e.getErrorCode()).isEqualTo(ErrorCode.EVALUATION_RUN_IN_PROGRESS);
        assertThat(jevService.isRunning(sid)).isFalse();
    }

    @Test
    @DisplayName("동기 JEV 가 먼저 선점했다면 재시도는 PENDING 을 만들지 않고 거부한다")
    void retryRejectedWhileSyncJevClaimed() throws Exception {
        Long sid = session();
        runService.claimSyncJev(sid);
        try {
            BusinessException e = org.junit.jupiter.api.Assertions.assertThrows(BusinessException.class,
                    () -> runService.retry(sid, userId));
            assertThat(e.getErrorCode()).isEqualTo(ErrorCode.JEV_EVALUATION_IN_PROGRESS);
            assertThat(count("select count(*) from evaluation_run where scan_session_id = ?", sid)).isZero();
        } finally {
            jevService.release(sid);
        }
    }

    @Test
    @DisplayName("비동기 평가가 쓰는 진입점은 자신의 진행 중 실행 때문에 막히지 않는다")
    void runEntryPointIgnoresActiveRun() {
        Long sid = session();
        runRepository.saveAndFlush(EvaluationRun.pending(sid, userId));

        assertThat(compositeService.evaluateForRun(sid, userId).total()).isZero();
        org.junit.jupiter.api.Assertions.assertThrows(BusinessException.class,
                () -> compositeService.evaluateSession(sid, userId));
    }

    @Test
    @DisplayName("아무도 맡지 않은 채 진행 중으로 남은 평가는 서버 재시작 없이 실패 처리되어 재시도할 수 있고, 맡은 실행은 건드리지 않는다")
    void reaperFailsOrphanedRunsAndRetryWorks() throws Exception {
        Long orphan = session();
        Long owned = session();
        Long fresh = session();
        Long orphanRun = insertRun(orphan, "RUNNING", "10 minutes");   // 실패 상태 저장까지 실패해 남은 행
        Long ownedRun = insertRun(owned, "PENDING", "10 minutes");     // 이 서버가 대기열에서 맡고 있는 행
        Long freshRun = insertRun(fresh, "PENDING", "0 seconds");      // 방금 등록되어 아직 추적 전인 행
        tracker.begin(ownedRun);
        try {
            reaper.failOrphanedRuns();

            assertThat(runStatus(orphanRun)).isEqualTo("FAILED");
            assertThat(jdbc.queryForObject("select error_message from evaluation_run where run_id = ?", String.class,
                    orphanRun)).contains("재시도");
            assertThat(runStatus(ownedRun)).isEqualTo("PENDING");
            assertThat(runStatus(freshRun)).isEqualTo("PENDING");
        } finally {
            tracker.end(ownedRun);
        }

        mockMvc.perform(post("/api/scan-sessions/" + orphan + "/evaluations/retry").with(
                        jwt().jwt(j -> j.subject(String.valueOf(userId)))
                                .authorities(new SimpleGrantedAuthority("ROLE_LIBRARIAN"))))
                .andExpect(status().isAccepted());   // 더 이상 EVAL_007 로 막히지 않는다
    }

    private Long insertRun(Long sid, String status, String age) {
        return jdbc.queryForObject("insert into evaluation_run (scan_session_id, status, created_at, updated_at) "
                + "values (?, ?, now() - ?::interval, now() - ?::interval) returning run_id", Long.class,
                sid, status, age, age);
    }

    private String runStatus(Long runId) {
        return jdbc.queryForObject("select status from evaluation_run where run_id = ?", String.class, runId);
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    private Long session() {
        Long sid = jdbc.queryForObject("insert into scan_session (session_name, target_area, status, created_by, "
                + "created_at, updated_at) values ('경합 테스트', ?, 'COMPLETED', ?, now(), now()) "
                + "returning scan_session_id", Long.class, prefix + "-Z", userId);
        sessionIds.add(sid);
        return sid;
    }
}
