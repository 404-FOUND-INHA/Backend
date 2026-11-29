package com.__found.smart_library.domain.evaluation.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * V10(종합 평가 실행 이력) 마이그레이션 검증. 임시 스키마에서 V7 까지 적용 -> 종합 평가 행 입력 -> 끝까지 적용 순서로
 * "이미 종합 평가를 실행한 DB" 상황을 재현해, 회차별로 실행 1건이 옮겨지는지 확인한다.
 */
@SpringBootTest
class CompositeEvaluationRunMigrationTest {

    @Autowired DataSource dataSource;

    private String schema;

    @BeforeEach
    void setUp() {
        schema = "mig_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    @AfterEach
    void dropSchema() throws Exception {
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
            st.execute("drop schema if exists " + schema + " cascade");
        }
    }

    @Test
    @DisplayName("종합 평가가 있는 회차마다 가장 최근 평가 시각으로 실행 1건을 옮기고, JEV만 있거나 평가가 없는 회차는 옮기지 않는다")
    void v10_backfillsOneRunPerEvaluatedSession() throws Exception {
        flyway("7").migrate();
        long user = id("insert into app_user (email, password_hash, name, role, status, created_at, updated_at) "
                + "values ('mig-run@test.com', 'h', '테스터', 'LIBRARIAN', 'ACTIVE', now(), now()) returning user_id");
        long older = session(user);
        long newer = session(user);
        long jevOnly = session(user);
        session(user); // 평가 없음
        long book1 = book("B1");
        long book2 = book("B2");
        evaluation(book1, older, "BACKEND", "v1", "2026-01-01 10:00:00");
        evaluation(book2, older, "BACKEND", "v2", "2026-01-02 10:00:00");
        evaluation(book1, newer, "BACKEND", null, "2026-02-01 10:00:00");
        evaluation(book1, newer, "JEV", "jev-1.14.0", "2026-03-01 10:00:00");
        evaluation(book1, jevOnly, "JEV", "jev-1.14.0", "2026-04-01 10:00:00");

        flyway(null).migrate();

        assertThat(strings("select scan_session_id || ':' || profile_version || ':' || total_books || ':' "
                + "|| coalesce(executed_by::text, '-') || ':' || executed_at from composite_evaluation_run "
                + "order by run_id")).containsExactly(
                older + ":v2:2:-:2026-01-02 10:00:00",
                newer + ":default:1:-:2026-02-01 10:00:00");
    }

    @Test
    @DisplayName("종합 평가가 없는 빈 DB에서도 V10이 성공하고 실행 이력은 비어 있다")
    void v10_onEmptyDatabase() throws Exception {
        flyway(null).migrate();
        assertThat(strings("select count(*)::text from composite_evaluation_run")).containsExactly("0");
    }

    // ---- helpers ----

    private long session(long user) throws SQLException {
        return id("insert into scan_session (session_name, target_area, status, created_by, created_at, updated_at) "
                + "values ('마이그레이션', 'Z', 'COMPLETED', " + user + ", now(), now()) returning scan_session_id");
    }

    private long book(String suffix) throws SQLException {
        return id("insert into book (registration_no, title, call_number_raw, classification_no, book_symbol, "
                + "lifecycle_status, loan_status, total_loan_count, version, created_at, updated_at) values ('MIG-"
                + suffix + "', '도서', 'x', 'c" + suffix + "', 's" + suffix + "', 'NORMAL', 'AVAILABLE', 0, 0, "
                + "now(), now()) returning book_id");
    }

    private void evaluation(long book, long session, String type, String version, String at) throws SQLException {
        id("insert into book_evaluation (book_id, scan_session_id, evaluation_type, model_version, candidate_status, "
                + "evaluated_at) values (" + book + ", " + session + ", '" + type + "', "
                + (version == null ? "null" : "'" + version + "'") + ", 'KEEP', timestamp '" + at + "') "
                + "returning evaluation_id");
    }

    private Flyway flyway(String target) {
        var config = Flyway.configure()
                .dataSource(dataSource)
                .schemas(schema)
                .createSchemas(true)
                .locations("classpath:db/migration");
        if (target != null) {
            config.target(target);
        }
        return config.load();
    }

    private long id(String sql) throws SQLException {
        try (Connection c = inSchema(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private List<String> strings(String sql) throws SQLException {
        List<String> out = new ArrayList<>();
        try (Connection c = inSchema(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                out.add(rs.getString(1));
            }
        }
        return out;
    }

    /** 임시 스키마를 기본 스키마로 쓰는 연결. 커넥션 풀에 돌려주기 전에 search_path 를 되돌린다. */
    private Connection inSchema() throws SQLException {
        Connection raw = dataSource.getConnection();
        String original = raw.getSchema();
        raw.setSchema(schema);
        return (Connection) java.lang.reflect.Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                    if (method.getName().equals("close")) {
                        raw.setSchema(original);
                    }
                    try {
                        return method.invoke(raw, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }
}
