package com.__found.smart_library.domain.scan.controller;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 회차 삭제와 다른 작업의 동시성. 실제 PostgreSQL 트랜잭션·락으로 검증한다.
 *
 * <p>두 가지로 나눈다. (1) 결정적 테스트: 다른 커넥션이 락(40401·40403·회차 행)을 쥔 동안 요청이 실제로 DB 락 대기에 들어가고
 * (pg_stat_activity 의 Lock 대기), 락을 풀면 이어서 끝나는지 확인한다. 어떤 락을 쓰는지를 직접 증명한다.
 * (2) 경쟁 테스트: 두 요청을 동시에 시작해 어떤 순서로 실행돼도 지켜져야 하는 불변식(500 없음, 고아 데이터 없음,
 * 둘 중 한 가지 직렬 순서와 일치)을 반복해서 확인한다. Thread.sleep 은 쓰지 않는다.
 */
@Import(com.__found.smart_library.domain.observation.controller.VisionTestParserConfig.class)
class ScanSessionDeleteConcurrencyTest extends ScanSessionDeleteTestSupport {

    private static final int REPEAT = 6;
    private static final int POOL_SIZE = 5;   // Hikari 풀(10)보다 작게 유지

    @Autowired DataSource dataSource;

    // ======== (1) 결정적: 락을 쥔 동안 대기한다 ========

    @Test
    @DisplayName("자료실 락(40401)을 다른 트랜잭션이 쥐고 있으면 삭제는 대기하고, 풀리면 이어서 성공한다")
    void delete_waitsForZoneLock() throws Exception {
        Fixture fx = fixture("IN_PROGRESS", 1);
        try (Holder holder = new Holder()) {
            holder.advisory(40401, fx.zone());
            MvcResult result = blockedThenReleased(holder, () -> deleteSession(fx.sessionId()));
            assertThat(status(result)).isEqualTo(200);
        }
        assertThat(sessionExists(fx.sessionId())).isFalse();
    }

    @Test
    @DisplayName("회차 락(40403)을 다른 트랜잭션이 쥐고 있으면 삭제는 대기하고, 풀리면 이어서 성공한다")
    void delete_waitsForSessionLock() throws Exception {
        Fixture fx = fixture("REVIEW", 1);
        try (Holder holder = new Holder()) {
            holder.advisory(40403, String.valueOf(fx.sessionId()));
            MvcResult result = blockedThenReleased(holder, () -> deleteSession(fx.sessionId()));
            assertThat(status(result)).isEqualTo(200);
        }
        assertThat(sessionExists(fx.sessionId())).isFalse();
    }

    @Test
    @DisplayName("회차 행 락(Vision 수신과 같은 FOR UPDATE)을 쥐고 있으면 삭제는 대기하고, 풀리면 이어서 성공한다")
    void delete_waitsForSessionRowLock() throws Exception {
        Fixture fx = fixture("IN_PROGRESS", 1);
        try (Holder holder = new Holder()) {
            holder.rowLock(fx.sessionId());
            MvcResult result = blockedThenReleased(holder, () -> deleteSession(fx.sessionId()));
            assertThat(status(result)).isEqualTo(200);
        }
        assertThat(sessionExists(fx.sessionId())).isFalse();
    }

    @Test
    @DisplayName("회차 락을 쥐고 있어도 락을 기다린 삭제는 풀린 뒤 최신 상태로 판단한다: 그 사이 확정되면 409 SCAN_011")
    void delete_revalidatesStatusAfterLock() throws Exception {
        Fixture fx = fixture("REVIEW", 1);
        try (Holder holder = new Holder()) {
            holder.advisory(40403, String.valueOf(fx.sessionId()));
            // 삭제가 락을 기다리는 동안 다른 트랜잭션이 회차를 확정한 것과 같은 상황(커밋 후 락 해제).
            holder.statement("update scan_session set status = 'COMPLETED' where scan_session_id = " + fx.sessionId());
            MvcResult result = blockedThenCommitted(holder, () -> deleteSession(fx.sessionId()));
            assertError(result, 409, "SCAN_011");
        }
        assertThat(sessionExists(fx.sessionId())).isTrue();
    }

    @Test
    @DisplayName("회차를 지정한 오손 기록 등록은 회차 락(40403)을 기다리고, 회차 없이 등록할 때는 기다리지 않는다")
    void conditionReport_waitsForSessionLockOnlyWhenSessionGiven() throws Exception {
        Fixture fx = fixture("REVIEW", 1);
        Long book = insertBook(fx.shelfIds().get(0));
        try (Holder holder = new Holder()) {
            holder.advisory(40403, String.valueOf(fx.sessionId()));
            // 회차 없이는 락과 무관하게 바로 끝난다.
            assertThat(status(createConditionReport(book, null))).isEqualTo(201);
            MvcResult result = blockedThenReleased(holder, () -> createConditionReport(book, fx.sessionId()));
            assertThat(status(result)).isEqualTo(201);
        }
        assertThat(count("select count(*) from book_condition_report where book_id = ?", book)).isEqualTo(2);
    }

    // ======== (2) 경쟁: 어떤 순서여도 불변식이 지켜진다 ========

    @Test
    @DisplayName("삭제와 Vision 결과 수신이 동시에 와도 삭제는 항상 성공하고 수신은 201 또는 404 이며 고아 데이터가 없다")
    void delete_vsVisionReceive() throws Exception {
        for (int i = 0; i < REPEAT; i++) {
            Fixture fx = fixture("IN_PROGRESS", 2);
            List<MvcResult> results = race(() -> deleteSession(fx.sessionId()), () -> receiveEmpty(fx));

            assertThat(status(results.get(0))).as("삭제").isEqualTo(200);
            int vision = status(results.get(1));
            assertThat(vision).as("Vision 수신 " + json(results.get(1))).isIn(201, 404);
            assertThat(sessionExists(fx.sessionId())).isFalse();
            assertThat(count("select count(*) from scan_session_shelf where scan_session_id = ?", fx.sessionId()))
                    .isZero();
            assertThat(observationCount(fx.sessionId())).isZero();
        }
    }

    @Test
    @DisplayName("삭제와 사서 검토 저장이 동시에 와도 삭제는 항상 성공하고 검토는 200 또는 404 이며 검토 데이터가 남지 않는다")
    void delete_vsReviewSave() throws Exception {
        for (int i = 0; i < REPEAT; i++) {
            Fixture fx = fixture("REVIEW", 1);
            Long observation = insertObservation(fx.sessionId(), fx.shelfIds().get(0), 1, "REVIEW_REQUIRED",
                    "NO_MATCH", null);
            List<MvcResult> results = race(() -> deleteSession(fx.sessionId()), () -> saveReview(fx.sessionId(),
                    observation));

            assertThat(status(results.get(0))).as("삭제").isEqualTo(200);
            assertThat(status(results.get(1))).as("검토 저장 " + json(results.get(1))).isIn(200, 404);
            assertThat(sessionExists(fx.sessionId())).isFalse();
            assertThat(count("select count(*) from review where observation_id = ?", observation)).isZero();
            assertThat(observationCount(fx.sessionId())).isZero();
        }
    }

    @Test
    @DisplayName("삭제와 회차 확정이 동시에 와도 한쪽만 이긴다: 확정이 먼저면 삭제 409 SCAN_011, 삭제가 먼저면 확정 404")
    void delete_vsFinalize() throws Exception {
        int finalized = 0;
        int deleted = 0;
        for (int i = 0; i < REPEAT; i++) {
            Fixture fx = fixture("REVIEW", 1);
            Long book = insertBook(fx.shelfIds().get(0));
            insertObservation(fx.sessionId(), fx.shelfIds().get(0), 1, "NORMAL", null, book);
            List<MvcResult> results = race(() -> deleteSession(fx.sessionId()), () -> finalizeSession(fx.sessionId()));

            int del = status(results.get(0));
            int fin = status(results.get(1));
            if (del == 200) {
                deleted++;
                assertError(results.get(1), 404, "SCAN_001");
                assertThat(sessionExists(fx.sessionId())).isFalse();
                assertThat(observationCount(fx.sessionId())).isZero();
            } else {
                finalized++;
                assertError(results.get(0), 409, "SCAN_011");
                assertThat(fin).as("확정 " + json(results.get(1))).isEqualTo(200);
                assertThat(sessionStatus(fx.sessionId())).isEqualTo("COMPLETED");
                assertThat(observationCount(fx.sessionId())).isEqualTo(1);
            }
        }
        assertThat(finalized + deleted).isEqualTo(REPEAT);
    }

    @Test
    @DisplayName("삭제와 같은 자료실의 신규 회차 생성이 동시에 와도 삭제는 성공하고 미완료 회차는 항상 최대 1개이다")
    void delete_vsCreateInSameZone() throws Exception {
        for (int i = 0; i < REPEAT; i++) {
            Fixture fx = fixture("IN_PROGRESS", 1);
            List<MvcResult> results = race(() -> deleteSession(fx.sessionId()), () -> createSession(fx.zone()));

            assertThat(status(results.get(0))).as("삭제").isEqualTo(200);
            int created = status(results.get(1));
            assertThat(created).as("생성 " + json(results.get(1))).isIn(201, 409);
            assertThat(sessionExists(fx.sessionId())).isFalse();
            long open = count("select count(*) from scan_session where target_area = ? "
                    + "and status in ('IN_PROGRESS', 'REVIEW')", fx.zone());
            // 삭제가 먼저 끝났으면 생성이 성공해 새 회차 1개, 생성이 먼저 거부됐으면 0개. 2개 이상은 있을 수 없다.
            assertThat(open).isEqualTo(created == 201 ? 1 : 0);
            if (created == 409) {
                assertError(results.get(1), 409, "SCAN_002");
            }
            // 다음 반복과 겹치지 않게 새로 만든 회차는 바로 지운다(자료실 prefix 정리 대상이기도 하다).
            jdbc.update("delete from scan_session_shelf where scan_session_id in (select scan_session_id from "
                    + "scan_session where target_area = ?)", fx.zone());
            jdbc.update("delete from scan_session where target_area = ?", fx.zone());
        }
    }

    @Test
    @DisplayName("삭제와 회차 지정 오손 기록 등록이 동시에 와도 500 이 없고 기록은 남더라도 회차 참조가 NULL 이다")
    void delete_vsConditionReportCreate() throws Exception {
        for (int i = 0; i < REPEAT; i++) {
            Fixture fx = fixture("REVIEW", 1);
            Long book = insertBook(fx.shelfIds().get(0));
            List<MvcResult> results = race(() -> deleteSession(fx.sessionId()),
                    () -> createConditionReport(book, fx.sessionId()));

            assertThat(status(results.get(0))).as("삭제").isEqualTo(200);
            int report = status(results.get(1));
            assertThat(report).as("오손 기록 " + json(results.get(1))).isIn(201, 404);
            long saved = count("select count(*) from book_condition_report where book_id = ?", book);
            assertThat(saved).isEqualTo(report == 201 ? 1 : 0);
            assertThat(count("select count(*) from book_condition_report where book_id = ? "
                    + "and scan_session_id is not null", book)).isZero();
            if (report == 404) {
                assertError(results.get(1), 404, "SCAN_001");
            }
        }
    }

    @Test
    @DisplayName("같은 회차를 동시에 5번 삭제하면 200 은 1건, 나머지는 404 이고 삭제 감사 로그는 1건이다")
    void delete_duplicateRequests_exactlyOneSucceeds() throws Exception {
        Populated p = populate("REVIEW");
        List<Callable<MvcResult>> tasks = new ArrayList<>();
        for (int i = 0; i < POOL_SIZE; i++) {
            tasks.add(() -> deleteSession(p.fx().sessionId()));
        }
        List<MvcResult> results = runAll(tasks);

        assertThat(results.stream().filter(r -> status(r) == 200)).hasSize(1);
        List<MvcResult> notFound = results.stream().filter(r -> status(r) == 404).toList();
        assertThat(notFound).hasSize(POOL_SIZE - 1);
        for (MvcResult r : notFound) {
            assertThat(json(r).get("code").asString()).isEqualTo("SCAN_001");
        }
        assertThat(sessionExists(p.fx().sessionId())).isFalse();
        assertThat(count("select count(*) from audit_log where entity_type = 'SCAN_SESSION' and entity_id = ?",
                p.fx().sessionId())).isEqualTo(1);
        // 오손 기록·작업은 한 번만 해제되고 그대로 남는다.
        assertThat(count("select count(*) from book_condition_report where condition_report_id = ? "
                + "and scan_session_id is null", p.report())).isEqualTo(1);
    }

    // ======== 도구 ========

    /** 두 요청을 동시에 시작한다. 결과는 [첫 번째, 두 번째] 순서. */
    @SafeVarargs
    private List<MvcResult> race(Callable<MvcResult>... tasks) throws Exception {
        return runAll(List.of(tasks));
    }

    private List<MvcResult> runAll(List<Callable<MvcResult>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch ready = new CountDownLatch(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<MvcResult>> futures = new ArrayList<>();
            for (Callable<MvcResult> task : tasks) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return task.call();
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<MvcResult> results = new ArrayList<>();
            for (Future<MvcResult> f : futures) {
                results.add(f.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            requestThreadsStillRunning = !shutdownAndAwait(pool);
        }
    }

    /** 요청을 시작해 DB 락 대기에 들어간 것을 확인한 뒤, 락을 풀고(롤백) 결과를 받는다. */
    private MvcResult blockedThenReleased(Holder holder, Callable<MvcResult> action) throws Exception {
        return blocked(holder, action, false);
    }

    /** 요청이 락 대기에 들어간 것을 확인한 뒤, 락을 쥔 트랜잭션을 커밋해 풀고 결과를 받는다. */
    private MvcResult blockedThenCommitted(Holder holder, Callable<MvcResult> action) throws Exception {
        return blocked(holder, action, true);
    }

    private MvcResult blocked(Holder holder, Callable<MvcResult> action, boolean commit) throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<MvcResult> future = pool.submit(action);
            awaitLockWait(future);
            assertThat(future.isDone()).as("락을 쥐고 있는 동안에는 끝나지 않아야 한다").isFalse();
            if (commit) {
                holder.commit();
            } else {
                holder.release();
            }
            return future.get(15, TimeUnit.SECONDS);
        } finally {
            requestThreadsStillRunning = !shutdownAndAwait(pool);
        }
    }

    /** 요청 스레드가 DB 락 대기(pg_stat_activity.wait_event_type = 'Lock')에 들어갈 때까지 기다린다. */
    private void awaitLockWait(Future<MvcResult> future) throws Exception {
        for (int i = 0; i < 100; i++) {
            if (future.isDone()) {
                throw new AssertionError("요청이 락 대기 없이 끝났습니다: " + resultOf(future));
            }
            Long waiting = jdbc.queryForObject("select count(*) from pg_stat_activity "
                    + "where datname = current_database() and wait_event_type = 'Lock' and pid <> pg_backend_pid()",
                    Long.class);
            if (waiting != null && waiting > 0) {
                return;
            }
            try {
                future.get(50, TimeUnit.MILLISECONDS);     // 대기 간격 겸 완료 확인
            } catch (TimeoutException expected) {
                // 아직 진행 중
            }
        }
        throw new AssertionError("요청이 DB 락 대기에 들어가지 않았습니다.");
    }

    private static String resultOf(Future<MvcResult> future) throws Exception {
        try {
            return future.get().getResponse().getContentAsString();
        } catch (ExecutionException e) {
            return String.valueOf(e.getCause());
        }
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

    private String sessionStatus(Long id) {
        return jdbc.queryForObject("select status from scan_session where scan_session_id = ?", String.class, id);
    }

    /** 별도 커넥션의 트랜잭션으로 락을 쥔다. 롤백(release) 또는 커밋(commit)으로 푼다. */
    private final class Holder implements AutoCloseable {
        private final Connection connection;
        private boolean open = true;

        Holder() throws Exception {
            connection = dataSource.getConnection();
            connection.setAutoCommit(false);
        }

        void advisory(int namespace, String key) throws Exception {
            try (PreparedStatement ps = connection.prepareStatement("select pg_advisory_xact_lock(?, hashtext(?))")) {
                ps.setInt(1, namespace);
                ps.setString(2, key);
                ps.execute();
            }
        }

        void rowLock(Long sessionId) throws Exception {
            try (PreparedStatement ps = connection.prepareStatement(
                    "select 1 from scan_session where scan_session_id = ? for update")) {
                ps.setLong(1, sessionId);
                ps.execute();
            }
        }

        void statement(String sql) throws Exception {
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                ps.executeUpdate();
            }
        }

        void release() throws Exception {
            finish(false);
        }

        void commit() throws Exception {
            finish(true);
        }

        private void finish(boolean commit) throws Exception {
            if (!open) {
                return;
            }
            open = false;
            if (commit) {
                connection.commit();
            } else {
                connection.rollback();
            }
            connection.setAutoCommit(true);
            connection.close();
        }

        @Override
        public void close() throws Exception {
            finish(false);
        }
    }
}
