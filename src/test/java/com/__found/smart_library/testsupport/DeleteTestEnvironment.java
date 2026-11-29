package com.__found.smart_library.testsupport;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.extension.ConditionEvaluationResult;
import org.junit.jupiter.api.extension.ExecutionCondition;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;

/**
 * 회차 삭제 테스트를 전용 환경에서만 실행하게 하는 보호 장치. 삭제 테스트는 실제로 커밋하고 데이터를 지우므로 개발 DB
 * (smart_library) 나 다른 용도의 DB 에 연결되면 안 된다.
 *
 * <p>두 겹으로 막는다. 어느 쪽도 Spring Context 를 만들기 전에 실행되므로 Flyway·DB 연결이 시작되지 않는다.
 * <ol>
 *   <li>{@link Condition}(JUnit 실행 조건): 실행 명령이 {@code DB_NAME=smart_library_delete_it} 와
 *       {@code SPRING_DATA_REDIS_DATABASE=2} 를 환경변수로 명시하지 않으면 테스트를 건너뛴다(실패가 아니라 스킵이라
 *       전체 테스트·CI 가 깨지지 않는다). 아무 환경변수도 없을 때 기본값으로 연결하는 일이 없다.</li>
 *   <li>{@link Initializer}(Spring 컨텍스트 초기화기): 실행을 선택했더라도 실제로 해석된 설정이 전용 환경이 아니면
 *       컨텍스트 시작 전에 예외로 막는다. <b>fail-closed</b> 방식이라, 단일 로컬 PostgreSQL 과 standalone Redis 외의
 *       연결 구성은 지원하지 않고 모호하면 거부한다.</li>
 * </ol>
 *
 * <p><b>허용하는 연결 설정</b>(이 목록 밖의 {@code spring.datasource.*}·{@code spring.flyway.*}·
 * {@code spring.data.redis.*} 키는 값과 무관하게 거부한다. 키 비교는 Spring 의 완화된 바인딩(환경변수
 * {@code SPRING_DATASOURCE_HIKARI_JDBC_URL} 와 {@code spring.datasource.hikari.jdbc-url} 가 같은 설정)을 따라 구분자와
 * 대소문자를 무시한다):
 * <ul>
 *   <li>PostgreSQL: {@code spring.datasource.url|username|password}. URL 은
 *       {@code jdbc:postgresql://(localhost|127.0.0.1|[::1]):포트/smart_library_delete_it} 형식만 허용하며 쿼리 옵션·
 *       다중 호스트·사용자 정보가 붙으면 거부한다. Hikari 의 {@code jdbc-url}·{@code data-source-class-name}·
 *       {@code data-source-properties}, JNDI, XA 같은 연결 재정의와 Flyway 의 별도 {@code url|user|password} 는 거부한다.
 *       Flyway 는 {@code enabled|locations} 만 허용한다.</li>
 *   <li>Redis: {@code spring.data.redis.host|port|password|database}. standalone 로컬 호스트의 DB 2 만 허용하며
 *       url·sentinel·cluster·ssl 등 그 밖의 설정은 거부한다.</li>
 *   <li>Hibernate/JPA 에 직접 전달하는 JDBC 연결 설정({@code spring.jpa.properties.hibernate.connection.*},
 *       {@code ...jakarta.persistence.jdbc.*}, 풀별 {@code hibernate.hikari.*} 등)은 거부한다. dialect·SQL 로그·
 *       {@code hibernate.jdbc.time_zone} 같은 일반 JPA 설정은 영향이 없다.</li>
 *   <li>PostgreSQL 드라이버가 접속 대상을 바꿀 수 있는 환경변수 {@code PGSERVICE}·{@code PGSERVICEFILE} 이 있으면 거부한다.</li>
 * </ul>
 * 설정을 열거할 수 없는 PropertySource 는 검사할 수 없지만, 그 값이 만드는 최종 URL·호스트·DB 는 아래 값 검사가 다시 막는다.
 */
public final class DeleteTestEnvironment {

    public static final String DATABASE = "smart_library_delete_it";
    public static final int REDIS_DATABASE = 2;

    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "::1", "[::1]");

    /** 허용하는 JDBC URL 형식 하나. 쿼리 옵션·다중 호스트·사용자 정보·포트 생략을 모두 거부한다. */
    private static final Pattern JDBC_URL =
            Pattern.compile("^jdbc:postgresql://(localhost|127\\.0\\.0\\.1|\\[::1\\]):(\\d{1,5})/"
                    + Pattern.quote(DATABASE) + "$");

    /** 연결 대상에 영향을 줄 수 있는 설정 영역(구분자·대소문자를 제거한 이름의 접두사). */
    private static final Set<String> GUARDED_PREFIXES = Set.of("springdatasource", "springflyway", "springdataredis");

    /** 지원하는 연결 설정 키(같은 방식으로 정규화한 이름). 이 밖의 키가 있으면 어떤 값이든 거부한다. */
    private static final Set<String> ALLOWED_KEYS = Set.of(
            "springdatasourceurl", "springdatasourceusername", "springdatasourcepassword",
            "springflywayenabled", "springflywaylocations",
            "springdataredishost", "springdataredisport", "springdataredispassword", "springdataredisdatabase");

    /**
     * {@code spring.jpa.properties.*} 로 Hibernate/JPA 에 직접 전달되는 JDBC 연결 설정. 이 영역은 키가 열려 있어(dialect·SQL 로그
     * 등 정상 설정도 많다) 허용 목록 대신 연결 관련 이름만 거부한다. 정규화한 이름에 아래 조각이 있으면 거부한다.
     */
    private static final String JPA_PROPERTIES_PREFIX = "springjpaproperties";
    private static final Set<String> JPA_CONNECTION_FRAGMENTS = Set.of(
            "hibernateconnection",                                  // hibernate.connection.url|datasource|driver_class|username|password ...
            "hibernatedatasource", "hibernatejdbcurl",
            "jakartapersistencejdbc", "javaxpersistencejdbc",        // (jakarta|javax).persistence.jdbc.url|user|password|driver
            "persistencejtadatasource", "persistencenonjtadatasource",
            "hibernatehikari", "hibernateagroal", "hibernatec3p0", "hibernateproxool");   // 풀별 연결 설정

    /** PostgreSQL 드라이버가 접속 대상을 바꿀 수 있는 환경변수. */
    private static final Set<String> DRIVER_TARGET_VARIABLES = Set.of("PGSERVICE", "PGSERVICEFILE");

    private DeleteTestEnvironment() {
    }

    /** 실행 명령이 전용 환경을 명시했는지. 명시하지 않았으면 그 이유를, 명시했으면 빈 값을 돌려준다. */
    static Optional<String> optInProblem(Function<String, String> env) {
        if (!DATABASE.equals(env.apply("DB_NAME"))) {
            return Optional.of("DB_NAME 환경변수가 " + DATABASE + " 가 아닙니다.");
        }
        if (!String.valueOf(REDIS_DATABASE).equals(env.apply("SPRING_DATA_REDIS_DATABASE"))) {
            return Optional.of("SPRING_DATA_REDIS_DATABASE 환경변수가 " + REDIS_DATABASE + " 가 아닙니다.");
        }
        return Optional.empty();
    }

    /**
     * 컨텍스트가 실제로 연결할 설정이 전용 환경인지 검사한다. 아니면 예외로 컨텍스트 시작을 막는다.
     * 값 검사 전에 지원하지 않는 연결 설정이 하나라도 있으면 먼저 거부한다.
     */
    static void verifyResolved(ConfigurableEnvironment env) {
        rejectUnsupportedConnectionSettings(env);
        for (String variable : DRIVER_TARGET_VARIABLES) {
            if (env.containsProperty(variable)) {
                throw blocked("PostgreSQL 접속 대상을 바꿀 수 있는 환경변수 " + variable + " 가 설정되어 있습니다.");
            }
        }

        String url = env.getProperty("spring.datasource.url");
        Matcher m = url == null ? null : JDBC_URL.matcher(url);
        if (m == null || !m.matches()) {
            throw blocked("spring.datasource.url 이 허용된 형식(jdbc:postgresql://localhost:포트/" + DATABASE
                    + ", 쿼리 옵션 없음)이 아닙니다: " + url);
        }
        int port = Integer.parseInt(m.group(2));
        if (port < 1 || port > 65535) {
            throw blocked("DB 포트가 올바르지 않습니다: " + port);
        }
        String redisHost = env.getProperty("spring.data.redis.host", "localhost");
        if (!LOCAL_HOSTS.contains(redisHost)) {
            throw blocked("Redis 호스트가 로컬이 아닙니다: " + redisHost);
        }
        Integer redisDb = env.getProperty("spring.data.redis.database", Integer.class, 0);
        if (redisDb != REDIS_DATABASE) {
            throw blocked("Redis DB 가 " + REDIS_DATABASE + " 가 아닙니다: " + redisDb);
        }
    }

    /** DB·Flyway·Redis 연결 설정 영역에서 지원 목록에 없는 키가 하나라도 있으면 거부한다. */
    private static void rejectUnsupportedConnectionSettings(ConfigurableEnvironment env) {
        Set<String> unsupported = new TreeSet<>();
        for (PropertySource<?> source : env.getPropertySources()) {
            if (!(source instanceof EnumerablePropertySource<?> enumerable)) {
                continue;
            }
            for (String name : enumerable.getPropertyNames()) {
                String key = normalize(name);
                boolean guardedArea = GUARDED_PREFIXES.stream().anyMatch(key::startsWith) && !ALLOWED_KEYS.contains(key);
                boolean jpaConnection = key.startsWith(JPA_PROPERTIES_PREFIX)
                        && JPA_CONNECTION_FRAGMENTS.stream().anyMatch(key::contains);
                if (guardedArea || jpaConnection) {
                    unsupported.add(name + " (" + source.getName() + ")");
                }
            }
        }
        if (!unsupported.isEmpty()) {
            throw blocked("지원하지 않는 연결 설정이 있습니다: " + unsupported);
        }
    }

    /** Spring 의 완화된 바인딩과 같게 구분자·대소문자를 무시한 이름. */
    static String normalize(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[._\\-\\[\\]]", "");
    }

    private static IllegalStateException blocked(String reason) {
        return new IllegalStateException("회차 삭제 테스트는 전용 환경(PostgreSQL " + DATABASE + ", Redis DB "
                + REDIS_DATABASE + ")에서만 실행할 수 있어 차단했습니다. 사유: " + reason);
    }

    /** JUnit 실행 조건: 전용 환경을 명시하지 않으면 테스트 클래스를 건너뛴다(Context 생성 전). */
    public static final class Condition implements ExecutionCondition {
        @Override
        public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext context) {
            return optInProblem(System::getenv)
                    .map(problem -> ConditionEvaluationResult.disabled("회차 삭제 테스트는 전용 환경에서만 실행합니다: "
                            + problem + " 실행 예: DB_NAME=" + DATABASE + " SPRING_DATA_REDIS_DATABASE="
                            + REDIS_DATABASE + " ./gradlew test --tests '*ScanSessionDelete*'"))
                    .orElseGet(() -> ConditionEvaluationResult.enabled("전용 환경이 명시되었습니다."));
        }
    }

    /** Spring 컨텍스트 초기화기: 설정이 해석된 뒤, 빈(DataSource·Flyway)이 만들어지기 전에 실행된다. */
    public static final class Initializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override
        public void initialize(ConfigurableApplicationContext context) {
            verifyResolved(context.getEnvironment());
        }
    }
}
