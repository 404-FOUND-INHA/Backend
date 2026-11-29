package com.__found.smart_library.domain.scan.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.__found.smart_library.domain.audit.entity.AuditLog;
import com.__found.smart_library.domain.audit.repository.AuditLogRepository;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * 삭제 도중 실패하면 전체가 롤백되는지. 삭제의 마지막 단계(삭제 감사 로그 저장)에서 실패시켜, 그 앞의 모든 삭제와 참조 해제가
 * 되돌려지는지 확인한다.
 *
 * <p>실패 주입은 감사 로그 Repository 를 감싼 테스트 전용 프록시로 하며 DB 에는 어떤 DDL(트리거·함수)도 만들지 않는다.
 * 지정한 회차의 삭제 감사 로그 저장만 실패하고 다른 호출은 그대로 위임한다. 운영 코드는 바꾸지 않는다.
 */
@Import(ScanSessionDeleteRollbackTest.FailureConfig.class)
class ScanSessionDeleteRollbackTest extends ScanSessionDeleteTestSupport {

    @Autowired FailingAuditHook hook;

    @AfterEach
    void resetHook() {
        hook.failForSessionId = null;
        hook.failures.set(0);
    }

    /** 지정한 회차의 SCAN_SESSION 감사 로그 저장만 실패시키는 AuditLogRepository 프록시. */
    static class FailingAuditHook implements BeanPostProcessor {
        volatile Long failForSessionId;
        final AtomicInteger failures = new AtomicInteger();

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            if (!(bean instanceof AuditLogRepository real)) {
                return bean;
            }
            return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {AuditLogRepository.class},
                    (proxy, method, args) -> {
                        if ("save".equals(method.getName()) && args != null && args.length == 1
                                && args[0] instanceof AuditLog log
                                && AuditLog.ENTITY_SCAN_SESSION.equals(log.getEntityType())
                                && log.getEntityId().equals(failForSessionId)) {
                            failures.incrementAndGet();
                            throw new IllegalStateException("audit log failure (test)");
                        }
                        try {
                            return method.invoke(real, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
        }
    }

    @TestConfiguration
    static class FailureConfig {
        @Bean
        static FailingAuditHook failingAuditHook() {
            return new FailingAuditHook();
        }
    }

    @Test
    @DisplayName("마지막 단계(삭제 감사 로그 저장)에서 실패하면 앞선 삭제·참조 해제까지 전부 롤백된다")
    void delete_failureAtLastStep_rollsBackEverything() throws Exception {
        Populated p = populate("REVIEW");
        Long id = p.fx().sessionId();
        Map<String, Object> before = snapshot(id);
        hook.failForSessionId = id;

        assertThat(status(deleteSession(id))).isEqualTo(500);

        assertThat(hook.failures.get()).as("주입한 실패가 실제로 발생해야 한다").isEqualTo(1);
        assertThat(snapshot(id)).isEqualTo(before);
        assertThat(jdbc.queryForObject("select status from scan_session where scan_session_id = ?", String.class, id))
                .isEqualTo("REVIEW");
        // 삭제 단계들이 이미 실행된 뒤의 실패였음에도 오손 기록·작업의 회차 참조 해제까지 되돌려졌다.
        assertThat(count("select count(*) from book_condition_report where condition_report_id = ? "
                + "and scan_session_id = ?", p.report(), id)).isEqualTo(1);
        assertThat(count("select count(*) from work_task where task_id = ? and scan_session_id = ?", p.task(), id))
                .isEqualTo(1);
        assertThat(count("select count(*) from review where review_id = ?", p.review())).isEqualTo(1);
    }

    @Test
    @DisplayName("실패 주입을 풀면 같은 회차가 정상적으로 삭제된다(실패가 데이터에 남기지 않았다)")
    void delete_afterFailure_succeeds() throws Exception {
        Populated p = populate("REVIEW");
        Long id = p.fx().sessionId();
        hook.failForSessionId = id;
        assertThat(status(deleteSession(id))).isEqualTo(500);

        hook.failForSessionId = null;
        assertThat(status(deleteSession(id))).isEqualTo(200);
        assertThat(sessionExists(id)).isFalse();
        assertThat(count("select count(*) from audit_log where entity_type = 'SCAN_SESSION' and entity_id = ?", id))
                .isEqualTo(1);
    }
}
