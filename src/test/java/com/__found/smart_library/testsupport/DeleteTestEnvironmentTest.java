package com.__found.smart_library.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

/**
 * 삭제 테스트 보호 장치의 판정 규칙. 모두 {@link MockEnvironment} 로 판정만 검사하므로 DB·Redis·Spring Context 에 접속하지
 * 않고 어떤 환경에서도 실행할 수 있다(보호 장치의 실패 여부를 실제 개발 DB 로 확인하지 않는다).
 */
class DeleteTestEnvironmentTest {

    private static final String URL = "jdbc:postgresql://localhost:5432/" + DeleteTestEnvironment.DATABASE;

    private static MockEnvironment valid() {
        return new MockEnvironment()
                .withProperty("spring.datasource.url", URL)
                .withProperty("spring.data.redis.database", "2");
    }

    private static void assertBlocked(MockEnvironment env) {
        assertThatThrownBy(() -> DeleteTestEnvironment.verifyResolved(env))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("차단");
    }

    // ---- 1차: 실행 선택(환경변수) ----

    @Test
    @DisplayName("전용 DB 이름과 Redis DB 2 를 환경변수로 명시했을 때만 실행을 허용한다")
    void optIn_requiresExplicitDedicatedEnvironment() {
        assertThat(DeleteTestEnvironment.optInProblem(
                Map.of("DB_NAME", "smart_library_delete_it", "SPRING_DATA_REDIS_DATABASE", "2")::get)).isEmpty();

        assertThat(DeleteTestEnvironment.optInProblem(Map.<String, String>of()::get)).isPresent();
        assertThat(DeleteTestEnvironment.optInProblem(
                Map.of("DB_NAME", "smart_library", "SPRING_DATA_REDIS_DATABASE", "2")::get)).isPresent();
        assertThat(DeleteTestEnvironment.optInProblem(
                Map.of("DB_NAME", "libsync_it", "SPRING_DATA_REDIS_DATABASE", "2")::get)).isPresent();
        assertThat(DeleteTestEnvironment.optInProblem(Map.of("DB_NAME", "smart_library_delete_it")::get)).isPresent();
        assertThat(DeleteTestEnvironment.optInProblem(
                Map.of("DB_NAME", "smart_library_delete_it", "SPRING_DATA_REDIS_DATABASE", "0")::get)).isPresent();
        assertThat(DeleteTestEnvironment.optInProblem(
                Map.of("DB_NAME", "smart_library_delete_it", "SPRING_DATA_REDIS_DATABASE", "1")::get)).isPresent();
    }

    // ---- 2차: 허용되는 설정 ----

    @Test
    @DisplayName("전용 DB·로컬 호스트·Redis DB 2 의 정상 설정은 통과한다(로컬 호스트 3종, Redis 호스트 생략은 localhost)")
    void resolved_dedicatedEnvironment_passes() {
        assertThatCode(() -> DeleteTestEnvironment.verifyResolved(valid())).doesNotThrowAnyException();
        for (String host : new String[] {"localhost", "127.0.0.1", "[::1]"}) {
            assertThatCode(() -> DeleteTestEnvironment.verifyResolved(valid().withProperty("spring.datasource.url",
                    "jdbc:postgresql://" + host + ":5432/smart_library_delete_it"))).doesNotThrowAnyException();
        }
        assertThatCode(() -> DeleteTestEnvironment.verifyResolved(valid()
                .withProperty("spring.datasource.username", "u").withProperty("spring.datasource.password", "p")
                .withProperty("spring.data.redis.host", "127.0.0.1").withProperty("spring.data.redis.port", "6379")
                .withProperty("spring.data.redis.password", "p")
                .withProperty("spring.flyway.enabled", "true")
                .withProperty("spring.flyway.locations", "classpath:db/migration")))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("실제 application.yml·dev 프로필 설정에 전용 환경 변수만 얹으면 통과하고, 환경변수가 없으면 차단한다")
    void resolved_realApplicationConfig() throws Exception {
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        MockEnvironment env = new MockEnvironment();
        // 실행 명령의 환경변수가 설정 파일보다 우선하는 것과 같게 맨 앞에 둔다.
        env.getPropertySources().addFirst(new SystemEnvironmentPropertySource("systemEnvironment", Map.of(
                "DB_NAME", "smart_library_delete_it", "SPRING_DATA_REDIS_DATABASE", "2")));
        for (String file : new String[] {"application.yml", "application-dev.yml"}) {
            for (PropertySource<?> source : loader.load(file, new ClassPathResource(file))) {
                env.getPropertySources().addLast(source);
            }
        }
        assertThatCode(() -> DeleteTestEnvironment.verifyResolved(env)).doesNotThrowAnyException();

        // 환경변수가 없으면 같은 설정이 개발 DB(smart_library)와 Redis DB 0 으로 해석되어 차단된다.
        MockEnvironment withoutEnv = new MockEnvironment();
        for (String file : new String[] {"application.yml", "application-dev.yml"}) {
            for (PropertySource<?> source : loader.load(file, new ClassPathResource(file))) {
                withoutEnv.getPropertySources().addLast(source);
            }
        }
        assertBlocked(withoutEnv);
    }

    // ---- 2차: PostgreSQL 차단 ----

    @Test
    @DisplayName("개발 DB·다른 DB 로 해석되면 Context 시작 전에 막는다")
    void resolved_otherDatabase_isBlocked() {
        for (String db : new String[] {"smart_library", "libsync_it", "postgres", "smart_library_delete_it2",
                "Smart_Library_Delete_It"}) {
            assertBlocked(valid().withProperty("spring.datasource.url", "jdbc:postgresql://localhost:5432/" + db));
        }
    }

    @Test
    @DisplayName("DB URL 이 없거나 허용된 형식이 아니면 막는다: 원격·다중 호스트·사용자 정보·포트 생략·다른 드라이버")
    void resolved_badOrRemoteUrl_isBlocked() {
        assertBlocked(new MockEnvironment().withProperty("spring.data.redis.database", "2"));
        for (String url : new String[] {
                "jdbc:mysql://localhost:3306/smart_library_delete_it",
                "jdbc:postgresql://db.example.com:5432/smart_library_delete_it",
                "jdbc:postgresql://localhost:5432,db.example.com:5432/smart_library_delete_it",
                "jdbc:postgresql://user:pw@localhost:5432/smart_library_delete_it",
                "jdbc:postgresql://localhost/smart_library_delete_it",
                "jdbc:postgresql:///smart_library_delete_it",
                "jdbc:postgresql://localhost:5432/smart_library_delete_it/",
                "jdbc:postgresql://localhost:5432/smart_library_delete_it\n",
                "jdbc:postgresql://localhost:5432/",
                "jdbc:postgresql://localhost:5432",
                ""}) {
            assertBlocked(valid().withProperty("spring.datasource.url", url));
        }
    }

    @Test
    @DisplayName("PostgreSQL URL 에 쿼리 옵션이 하나라도 붙으면 막는다(접속 대상·스키마·서비스·사용자를 바꿀 수 있다)")
    void resolved_urlWithQueryOptions_isBlocked() {
        for (String query : new String[] {"ssl=false", "currentSchema=other", "service=prod", "user=other",
                "targetServerType=primary", "options=-c%20search_path=public", "PGDBNAME=smart_library",
                "connectionInitSql=x", "loadBalanceHosts=true", ""}) {
            assertBlocked(valid().withProperty("spring.datasource.url", URL + "?" + query));
        }
    }

    @Test
    @DisplayName("기본 URL 은 전용 DB 인데 Hikari JDBC URL 이 개발 DB 면 막고, 같은 전용 DB 를 가리켜도 재정의 자체를 허용하지 않는다")
    void resolved_hikariJdbcUrlOverride_isBlocked() {
        assertBlocked(valid().withProperty("spring.datasource.hikari.jdbc-url",
                "jdbc:postgresql://localhost:5432/smart_library"));
        assertBlocked(valid().withProperty("spring.datasource.hikari.jdbc-url", URL));
    }

    @Test
    @DisplayName("기본 URL 은 전용 DB 인데 Flyway URL 이 별도 DB 면 막고, Flyway 의 별도 연결 설정은 모두 허용하지 않는다")
    void resolved_flywayConnectionOverride_isBlocked() {
        assertBlocked(valid().withProperty("spring.flyway.url", "jdbc:postgresql://localhost:5432/smart_library"));
        assertBlocked(valid().withProperty("spring.flyway.url", URL));
        assertBlocked(valid().withProperty("spring.flyway.user", "other"));
        assertBlocked(valid().withProperty("spring.flyway.password", "other"));
        assertBlocked(valid().withProperty("spring.flyway.driver-class-name", "org.postgresql.Driver"));
        assertBlocked(valid().withProperty("spring.flyway.jdbc-properties.currentSchema", "other"));
        assertBlocked(valid().withProperty("spring.flyway.init-sqls", "select 1"));
    }

    @Test
    @DisplayName("지원하지 않는 DataSource 연결 재설정(Hikari 드라이버·DataSource 속성, JNDI, XA, 다른 풀)이 있으면 막는다")
    void resolved_unsupportedDataSourceSettings_areBlocked() {
        String[] keys = {
                "spring.datasource.hikari.data-source-class-name",
                "spring.datasource.hikari.data-source-properties.databaseName",
                "spring.datasource.hikari.data-source-properties.serverName",
                "spring.datasource.hikari.driver-class-name",
                "spring.datasource.hikari.connection-init-sql",
                "spring.datasource.driver-class-name",
                "spring.datasource.jndi-name",
                "spring.datasource.type",
                "spring.datasource.xa.data-source-class-name",
                "spring.datasource.xa.properties.url",
                "spring.datasource.tomcat.url",
                "spring.datasource.dbcp2.url"};
        for (String key : keys) {
            assertBlocked(valid().withProperty(key, "x"));
        }
    }

    @Test
    @DisplayName("Hibernate/JPA 에 직접 전달하는 JDBC 연결 설정(spring.jpa.properties.*)이 있으면 막는다")
    void resolved_jpaPropertiesConnectionSettings_areBlocked() {
        String[] keys = {
                "spring.jpa.properties.hibernate.connection.url",
                "spring.jpa.properties.hibernate.connection.username",
                "spring.jpa.properties.hibernate.connection.password",
                "spring.jpa.properties.hibernate.connection.driver_class",
                "spring.jpa.properties.hibernate.connection.datasource",
                "spring.jpa.properties.hibernate.connection.provider_class",
                "spring.jpa.properties.hibernate.datasource",
                "spring.jpa.properties.jakarta.persistence.jdbc.url",
                "spring.jpa.properties.jakarta.persistence.jdbc.user",
                "spring.jpa.properties.jakarta.persistence.jdbc.password",
                "spring.jpa.properties.jakarta.persistence.jdbc.driver",
                "spring.jpa.properties.javax.persistence.jdbc.url",
                "spring.jpa.properties.jakarta.persistence.jtaDataSource",
                "spring.jpa.properties.jakarta.persistence.nonJtaDataSource",
                "spring.jpa.properties.hibernate.hikari.jdbcUrl",
                "spring.jpa.properties.hibernate.agroal.jdbcUrl",
                "spring.jpa.properties.hibernate.c3p0.max_size"};
        for (String key : keys) {
            assertBlocked(valid().withProperty(key, "jdbc:postgresql://localhost:5432/smart_library"));
            assertBlocked(valid().withProperty(key, URL));    // 전용 DB 를 가리켜도 재정의 자체를 허용하지 않는다
        }
    }

    @Test
    @DisplayName("환경변수로 지정한 JPA 연결 설정도 같은 이름으로 인식해 막는다")
    void resolved_jpaPropertiesEnvironmentVariables_areBlocked() {
        for (String variable : new String[] {"SPRING_JPA_PROPERTIES_HIBERNATE_CONNECTION_URL",
                "SPRING_JPA_PROPERTIES_JAKARTA_PERSISTENCE_JDBC_URL"}) {
            MockEnvironment env = valid();
            env.getPropertySources().addFirst(new SystemEnvironmentPropertySource("systemEnvironment",
                    Map.<String, Object>of(variable, "jdbc:postgresql://localhost:5432/smart_library")));
            assertBlocked(env);
        }
    }

    @Test
    @DisplayName("연결과 무관한 일반 JPA 설정(dialect·SQL 로그·시간대·DDL·배치 크기)은 기존대로 허용한다")
    void resolved_ordinaryJpaSettings_areAllowed() {
        assertThatCode(() -> DeleteTestEnvironment.verifyResolved(valid()
                .withProperty("spring.jpa.open-in-view", "false")
                .withProperty("spring.jpa.show-sql", "true")
                .withProperty("spring.jpa.hibernate.ddl-auto", "validate")
                .withProperty("spring.jpa.database-platform", "org.hibernate.dialect.PostgreSQLDialect")
                .withProperty("spring.jpa.properties.hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect")
                .withProperty("spring.jpa.properties.hibernate.format_sql", "true")
                .withProperty("spring.jpa.properties.hibernate.show_sql", "true")
                .withProperty("spring.jpa.properties.hibernate.jdbc.time_zone", "Asia/Seoul")
                .withProperty("spring.jpa.properties.hibernate.jdbc.batch_size", "50")
                .withProperty("spring.jpa.properties.hibernate.default_schema", "public")
                .withProperty("spring.jpa.properties.hibernate.generate_statistics", "true")))
                .doesNotThrowAnyException();
    }

    // ---- 2차: Redis 차단 ----

    @Test
    @DisplayName("Redis DB 가 2 가 아니거나 생략됐거나 원격 호스트면 막는다")
    void resolved_redisOutsideDedicatedDatabase_isBlocked() {
        for (String redisDb : new String[] {"0", "1", "3"}) {
            assertBlocked(valid().withProperty("spring.data.redis.database", redisDb));
        }
        assertBlocked(new MockEnvironment().withProperty("spring.datasource.url", URL));
        assertThatThrownBy(() -> DeleteTestEnvironment.verifyResolved(valid()
                .withProperty("spring.data.redis.host", "redis.example.com")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("호스트");
    }

    @Test
    @DisplayName("Redis URL·Sentinel·Cluster·SSL 등 standalone 이 아닌 연결 설정이 있으면 DB 2 가 맞아도 막는다")
    void resolved_nonStandaloneRedis_isBlocked() {
        assertBlocked(valid().withProperty("spring.data.redis.url", "redis://localhost:6379/2"));
        assertBlocked(valid().withProperty("spring.data.redis.sentinel.master", "mymaster"));
        assertBlocked(valid().withProperty("spring.data.redis.sentinel.nodes[0]", "localhost:26379"));
        assertBlocked(valid().withProperty("spring.data.redis.sentinel.password", "p"));
        assertBlocked(valid().withProperty("spring.data.redis.cluster.nodes", "localhost:7000,localhost:7001"));
        assertBlocked(valid().withProperty("spring.data.redis.cluster.max-redirects", "3"));
        assertBlocked(valid().withProperty("spring.data.redis.ssl.enabled", "true"));
        assertBlocked(valid().withProperty("spring.data.redis.username", "u"));
        assertBlocked(valid().withProperty("spring.data.redis.client-type", "jedis"));
    }

    @Test
    @DisplayName("기본 Redis 설정이 올바르더라도 다른 설정(Sentinel·Cluster·URL)이 접속 대상을 덮어쓰면 막는다")
    void resolved_otherRedisSettingOverridesDefaults_isBlocked() {
        MockEnvironment env = valid()
                .withProperty("spring.data.redis.host", "localhost").withProperty("spring.data.redis.port", "6379");
        assertThatCode(() -> DeleteTestEnvironment.verifyResolved(env)).doesNotThrowAnyException();

        assertBlocked(env.withProperty("spring.data.redis.sentinel.master", "other-master"));
    }

    // ---- 환경변수 이름이 Spring 이 인식하는 이름과 같다 ----

    @Test
    @DisplayName("환경변수로 지정한 연결 재설정도 Spring 의 완화된 바인딩과 같은 이름으로 인식해 막는다")
    void resolved_environmentVariableNames_matchSpringBinding() {
        Map<String, String> variables = Map.of(
                "SPRING_DATASOURCE_HIKARI_JDBC_URL", "jdbc:postgresql://localhost:5432/smart_library",
                "SPRING_FLYWAY_URL", "jdbc:postgresql://localhost:5432/smart_library",
                "SPRING_DATA_REDIS_SENTINEL_MASTER", "mymaster",
                "SPRING_DATA_REDIS_CLUSTER_NODES", "localhost:7000",
                "SPRING_DATA_REDIS_URL", "redis://localhost:6379/0");
        Map<String, String> springNames = Map.of(
                "SPRING_DATASOURCE_HIKARI_JDBC_URL", "spring.datasource.hikari.jdbc-url",
                "SPRING_FLYWAY_URL", "spring.flyway.url",
                "SPRING_DATA_REDIS_SENTINEL_MASTER", "spring.data.redis.sentinel.master",
                "SPRING_DATA_REDIS_CLUSTER_NODES", "spring.data.redis.cluster.nodes",
                "SPRING_DATA_REDIS_URL", "spring.data.redis.url");

        for (Map.Entry<String, String> variable : variables.entrySet()) {
            MockEnvironment env = valid();
            env.getPropertySources().addFirst(new SystemEnvironmentPropertySource("systemEnvironment",
                    Map.<String, Object>of(variable.getKey(), variable.getValue())));

            // Spring Boot 가 이 환경변수를 실제로 그 설정으로 바인딩하는지 먼저 확인한다(이름 대응이 맞다는 근거).
            ConfigurationPropertySources.attach(env);
            String springName = springNames.get(variable.getKey());
            assertThat(Binder.get(env).bind(springName, String.class).orElse(null))
                    .as(variable.getKey() + " -> " + springName).isEqualTo(variable.getValue());

            assertBlocked(env);
        }
    }

    @Test
    @DisplayName("환경변수로 지정한 허용 설정(DB URL 은 전용 DB, Redis DB 2)은 정상 통과하고 다른 DB 면 막는다")
    void resolved_allowedEnvironmentVariables() {
        MockEnvironment env = new MockEnvironment();
        env.getPropertySources().addFirst(new SystemEnvironmentPropertySource("systemEnvironment", Map.of(
                "SPRING_DATASOURCE_URL", URL, "SPRING_DATA_REDIS_DATABASE", "2")));
        assertThatCode(() -> DeleteTestEnvironment.verifyResolved(env)).doesNotThrowAnyException();

        MockEnvironment other = new MockEnvironment();
        other.getPropertySources().addFirst(new SystemEnvironmentPropertySource("systemEnvironment", Map.of(
                "SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/smart_library",
                "SPRING_DATA_REDIS_DATABASE", "2")));
        assertBlocked(other);
    }

    @Test
    @DisplayName("PostgreSQL 드라이버가 접속 대상을 바꿀 수 있는 PGSERVICE·PGSERVICEFILE 환경변수가 있으면 막는다")
    void resolved_driverServiceVariables_areBlocked() {
        for (String variable : new String[] {"PGSERVICE", "PGSERVICEFILE"}) {
            MockEnvironment env = valid();
            env.getPropertySources().addFirst(new SystemEnvironmentPropertySource("systemEnvironment",
                    Map.<String, Object>of(variable, "x")));
            assertBlocked(env);
        }
    }

    @Test
    @DisplayName("이름 정규화는 구분자·대소문자·인덱스 표기를 무시한다")
    void normalize_ignoresSeparatorsAndCase() {
        assertThat(DeleteTestEnvironment.normalize("spring.datasource.hikari.jdbc-url"))
                .isEqualTo(DeleteTestEnvironment.normalize("SPRING_DATASOURCE_HIKARI_JDBC_URL"))
                .isEqualTo("springdatasourcehikarijdbcurl");
        assertThat(DeleteTestEnvironment.normalize("spring.data.redis.sentinel.nodes[0]"))
                .isEqualTo("springdataredissentinelnodes0");
    }
}
