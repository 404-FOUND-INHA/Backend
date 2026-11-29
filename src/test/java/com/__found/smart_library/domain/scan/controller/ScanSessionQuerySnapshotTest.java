package com.__found.smart_library.domain.scan.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.__found.smart_library.domain.review.repository.ReviewQueryRepository;
import com.__found.smart_library.domain.scan.repository.ScanSessionRepository;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * 조회 도중 회차 삭제가 커밋돼도 한 응답은 하나의 시점(스냅샷)만 보여야 한다.
 *
 * <p>조회 트랜잭션을 "첫 SELECT 이후 다음 SELECT 직전"에서 CountDownLatch 로 멈춰 세우고, 그 사이 다른 스레드(별도 DB
 * 트랜잭션)에서 삭제 API 를 실제로 커밋한 뒤 조회를 재개한다. Thread.sleep 은 쓰지 않는다. 멈추는 지점은 Repository 를
 * 감싼 테스트 전용 프록시이며 실제 쿼리를 먼저 그대로 실행한 뒤에만 훅을 호출한다(운영 코드 무변경).
 * 이미 시작된 조회가 삭제 전의 일관된 데이터를 돌려주는 것은 허용되고, 삭제 전후가 섞이는 것만 결함이다.
 */
@Import(ScanSessionQuerySnapshotTest.HookConfig.class)
class ScanSessionQuerySnapshotTest extends ScanSessionDeleteTestSupport {

    @Autowired QueryHook hook;

    @AfterEach
    void resetHook() {
        hook.afterCall = name -> { };
    }

    /** 조회 Repository 메서드가 실제 쿼리를 마친 직후 호출되는 테스트 전용 훅. */
    static class QueryHook implements BeanPostProcessor {
        volatile Consumer<String> afterCall = name -> { };

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            boolean sessionRepository = bean instanceof ScanSessionRepository;
            boolean reviewQuery = bean instanceof ReviewQueryRepository;
            if (!sessionRepository && !reviewQuery) {
                return bean;
            }
            String owner = sessionRepository ? "Session." : "Review.";
            ProxyFactory factory = new ProxyFactory(bean);
            factory.setProxyTargetClass(reviewQuery);     // ReviewQueryRepository 는 인터페이스가 없는 클래스
            factory.addAdvice((MethodInterceptor) invocation -> {
                Object result = invocation.proceed();
                afterCall.accept(owner + invocation.getMethod().getName());
                return result;
            });
            return factory.getProxy();
        }
    }

    @TestConfiguration
    static class HookConfig {
        @Bean
        static QueryHook queryHook() {
            return new QueryHook();
        }
    }

    /** 조회 스레드가 멈출 지점에 도달했음(reached)과 재개 허가(proceed) 신호. 첫 번째 도달만 멈춘다. */
    private static final class Gate {
        final CountDownLatch reached = new CountDownLatch(1);
        final CountDownLatch proceed = new CountDownLatch(1);
        private final AtomicBoolean fired = new AtomicBoolean();

        Consumer<String> pauseAfter(String methodName) {
            return name -> {
                if (!name.equals(methodName) || !fired.compareAndSet(false, true)) {
                    return;
                }
                reached.countDown();
                try {
                    if (!proceed.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("테스트가 조회 재개를 허가하지 않았습니다.");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            };
        }
    }

    @Test
    @DisplayName("회차 상세 조회 중 회차 삭제가 커밋돼도 응답은 삭제 전 기본 정보와 층 정보가 같은 시점이고, 이후 조회는 404 이다")
    void getSession_deleteCommitsMidQuery_responseIsSingleSnapshot() throws Exception {
        Fixture fx = fixture("REVIEW", 1);
        String url = "/api/scan-sessions/" + fx.sessionId();
        JsonNode beforeDelete = data(fetch(url));
        assertThat(beforeDelete.get("floorNo").asInt()).isEqualTo(1);

        // 회차 조회 직후 멈춤 → [여기서 삭제 커밋] → 서가 층 조회
        Gate gate = new Gate();
        hook.afterCall = gate.pauseAfter("Session.findById");
        JsonNode midQuery = queryWithConcurrentDelete(url, gate, fx.sessionId());

        assertThat(sessionExists(fx.sessionId())).isFalse();
        assertThat(midQuery.get("id").asLong()).isEqualTo(fx.sessionId());
        assertThat(midQuery.get("floorNo").isNull()).as("회차는 삭제 전인데 층 정보만 삭제 후(null)이면 섞인 응답").isFalse();
        assertThat(midQuery).as("조회 도중 커밋된 삭제가 섞이지 않고 삭제 전 응답과 완전히 같아야 한다")
                .isEqualTo(beforeDelete);

        assertError(fetch(url), 404, "SCAN_001");
    }

    @Test
    @DisplayName("회차 목록 조회 중 회차 삭제가 커밋돼도 목록의 회차 정보와 층 정보가 같은 시점이다")
    void getSessions_deleteCommitsMidQuery_responseIsSingleSnapshot() throws Exception {
        Fixture fx = fixture("REVIEW", 1);
        String url = "/api/scan-sessions?status=REVIEW&size=100";
        JsonNode beforeDelete = findItem(data(fetch(url)), fx.sessionId());
        assertThat(beforeDelete.get("floorNo").asInt()).isEqualTo(1);

        // 회차 페이지 조회 직후 멈춤 → [여기서 삭제 커밋] → 서가 층 일괄 조회
        Gate gate = new Gate();
        hook.afterCall = gate.pauseAfter("Session.findByStatusIn");
        JsonNode midQuery = queryWithConcurrentDelete(url, gate, fx.sessionId());

        assertThat(sessionExists(fx.sessionId())).isFalse();
        JsonNode item = findItem(midQuery, fx.sessionId());
        assertThat(item.get("floorNo").isNull()).as("회차는 목록에 있는데 층 정보만 삭제 후(null)이면 섞인 응답").isFalse();
        assertThat(item).isEqualTo(beforeDelete);

        assertThat(findItemOrNull(data(fetch(url)), fx.sessionId())).isNull();
    }

    @Test
    @DisplayName("검토 목록 조회 중 회차 삭제가 커밋돼도 목록·전체 건수·진행 요약이 모두 삭제 전 같은 시점이다")
    void reviewList_deleteCommitsMidQuery_responseIsSingleSnapshot() throws Exception {
        Fixture fx = fixture("REVIEW", 1);
        Long first = insertObservation(fx.sessionId(), fx.shelfIds().get(0), 1, "REVIEW_REQUIRED", "NO_MATCH", null);
        insertObservation(fx.sessionId(), fx.shelfIds().get(0), 2, "REVIEW_REQUIRED", "NO_MATCH", null);
        insertReview(first);
        String url = "/api/scan-sessions/" + fx.sessionId() + "/reviews";
        JsonNode beforeDelete = data(fetch(url));
        assertThat(beforeDelete.get("items").get("content")).hasSize(2);
        assertThat(beforeDelete.get("items").get("totalElements").asInt()).isEqualTo(2);
        assertThat(beforeDelete.get("summary").get("totalRequired").asInt()).isEqualTo(2);
        assertThat(beforeDelete.get("summary").get("reviewed").asInt()).isEqualTo(1);

        // 검토 목록 조회 직후 멈춤 → [여기서 삭제 커밋] → 전체 건수 → 진행 요약
        Gate gate = new Gate();
        hook.afterCall = gate.pauseAfter("Review.findItems");
        JsonNode midQuery = queryWithConcurrentDelete(url, gate, fx.sessionId());

        assertThat(sessionExists(fx.sessionId())).isFalse();
        assertThat(midQuery.get("items").get("content")).hasSize(2);
        assertThat(midQuery.get("items").get("totalElements").asInt())
                .as("목록은 삭제 전 2건인데 전체 건수만 삭제 후(0)이면 섞인 응답").isEqualTo(2);
        assertThat(midQuery.get("summary").get("totalRequired").asInt()).isEqualTo(2);
        assertThat(midQuery).as("삭제 전 응답과 완전히 같아야 한다").isEqualTo(beforeDelete);

        assertError(fetch(url), 404, "SCAN_001");
    }

    // ---- 도구 ----

    private MvcResult fetch(String url) throws Exception {
        return mockMvc.perform(get(url).with(librarian())).andReturn();
    }

    private JsonNode data(MvcResult result) throws Exception {
        assertThat(status(result)).as(result.getResponse().getContentAsString()).isEqualTo(200);
        return json(result).get("data");
    }

    private JsonNode findItem(JsonNode page, Long sessionId) {
        JsonNode item = findItemOrNull(page, sessionId);
        assertThat(item).as("목록에 회차 " + sessionId + " 가 있어야 한다").isNotNull();
        return item;
    }

    private JsonNode findItemOrNull(JsonNode page, Long sessionId) {
        for (JsonNode item : page.get("content")) {
            if (item.get("id").asLong() == sessionId) {
                return item;
            }
        }
        return null;
    }

    /**
     * 조회를 다른 스레드에서 시작해 멈춤 지점까지 보낸 뒤, 이 스레드에서 삭제 API 를 실제로 커밋(200)하고 조회를 재개해
     * 응답을 받는다.
     */
    private JsonNode queryWithConcurrentDelete(String url, Gate gate, Long sessionIdToDelete) throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<MvcResult> query = pool.submit(() -> fetch(url));
            assertThat(gate.reached.await(15, TimeUnit.SECONDS)).as("조회가 멈춤 지점에 도달해야 한다").isTrue();
            assertThat(status(deleteSession(sessionIdToDelete))).isEqualTo(200);   // 조회 트랜잭션이 열려 있는 동안 커밋
            gate.proceed.countDown();                                              // 삭제가 끝난 뒤에만 조회를 재개한다
            return data(query.get(30, TimeUnit.SECONDS));
        } finally {
            gate.proceed.countDown();                                              // 실패 시에도 대기 중인 조회를 풀어 준다
            requestThreadsStillRunning = !shutdownAndAwait(pool);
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
}
