package com.__found.smart_library.domain.scan.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.__found.smart_library.domain.user.entity.AppUser;
import com.__found.smart_library.testsupport.DeleteTestEnvironment;
import com.__found.smart_library.domain.user.entity.UserRole;
import com.__found.smart_library.domain.user.repository.AppUserRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 회차 삭제 테스트 공통 도구. 삭제·락·롤백을 실제 커밋으로 검증하므로 테스트마다 고유한 prefix 로 데이터를 만들고, 끝나면
 * 그 prefix 의 데이터만 지운 뒤 잔여 여부를 확인한다(다른 데이터는 건드리지 않는다). 시드에 의존하지 않는다.
 *
 * <p>전용 환경(PostgreSQL smart_library_delete_it, Redis DB 2)에서만 실행된다. 환경변수로 명시하지 않으면 건너뛰고(Context
 * 생성 전), 명시했어도 실제로 해석된 설정이 다르면 Context 시작 전에 막는다. 자세한 규칙은 {@link DeleteTestEnvironment}.
 */
@ExtendWith(DeleteTestEnvironment.Condition.class)
@ContextConfiguration(initializers = DeleteTestEnvironment.Initializer.class)
// 실제 커밋으로 회차를 확정하므로 자동 가치평가(비동기)가 정리 중인 데이터와 경합하지 않게 끈다.
@SpringBootTest(properties = {"app.vision.api-key=" + ScanSessionDeleteTestSupport.API_KEY,
        "app.evaluation.auto-start=false"})
@AutoConfigureMockMvc
abstract class ScanSessionDeleteTestSupport {

    static final String API_KEY = "test-only-vision-api-key-not-a-secret-000001";

    @Autowired protected MockMvc mockMvc;
    @Autowired protected ObjectMapper objectMapper;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired AppUserRepository userRepository;

    /** shelf.zone 은 VARCHAR(30) 이므로 짧게 쓴다. */
    protected final String prefix = "TD" + UUID.randomUUID().toString().substring(0, 8);
    protected Long userId;
    protected Long otherUserId;
    protected int seq = 0;
    /** 요청 스레드가 종료 대기 시간 안에 끝나지 않았는지. true 이면 진행 중인 요청과 경쟁하므로 정리하지 않는다. */
    protected boolean requestThreadsStillRunning;

    private final List<Long> sessionIds = new ArrayList<>();
    private final List<Long> observationIds = new ArrayList<>();
    private final List<Long> reviewIds = new ArrayList<>();

    protected record Fixture(Long sessionId, String zone, List<Long> shelfIds, List<String> shelfCodes) {
    }

    @BeforeEach
    void createUsers() {
        userId = newUser(UserRole.LIBRARIAN);
        otherUserId = newUser(UserRole.STUDENT_WORKER);
    }

    private Long newUser(UserRole role) {
        return userRepository.saveAndFlush(AppUser.builder()
                .email("delete-" + UUID.randomUUID() + "@test.com")
                .passwordHash("hash")
                .name("테스터")
                .role(role)
                .build()).getId();
    }

    @AfterEach
    void cleanUp() {
        if (requestThreadsStillRunning) {
            throw new IllegalStateException("요청 스레드가 종료되지 않아 DB 정리를 건너뜁니다. 잔여 데이터 prefix=" + prefix);
        }
        String z = prefix + "%";
        String books = "select book_id from book where registration_no like ?";
        String sessions = "select scan_session_id from scan_session where target_area like ?";

        deleteAuditLogs(books, z);
        jdbc.update("delete from evaluation_criterion_result where evaluation_id in "
                + "(select evaluation_id from book_evaluation where book_id in (" + books + "))", z);
        jdbc.update("delete from book_evaluation where book_id in (" + books + ")", z);
        jdbc.update("delete from missing_candidate where book_id in (" + books + ")", z);
        jdbc.update("delete from work_task where instruction like ?", z);
        jdbc.update("delete from book_condition_report where book_id in (" + books + ")", z);
        jdbc.update("delete from loan where book_id in (" + books + ")", z);
        jdbc.update("delete from evaluation_run where scan_session_id in (" + sessions + ")", z);
        jdbc.update("delete from scan_session_assignee where scan_session_id in (" + sessions + ")", z);
        jdbc.update("delete from review where observation_id in (select observation_id from book_observation "
                + "where scan_session_id in (" + sessions + "))", z);
        jdbc.update("delete from observation_match_candidate where observation_id in "
                + "(select observation_id from book_observation where scan_session_id in (" + sessions + "))", z);
        jdbc.update("delete from book_observation where scan_session_id in (" + sessions + ")", z);
        jdbc.update("delete from scan_session_shelf where scan_session_id in (" + sessions + ")", z);
        jdbc.update("delete from scan_session where target_area like ?", z);
        // 자료실이 없는 회차(target_area null)는 prefix 로 찾을 수 없어 추적한 ID 로 지운다.
        for (Long id : sessionIds) {
            jdbc.update("delete from evaluation_run where scan_session_id = ?", id);
            jdbc.update("delete from scan_session_shelf where scan_session_id = ?", id);
            jdbc.update("delete from scan_session where scan_session_id = ?", id);
        }
        jdbc.update("delete from book where registration_no like ?", z);
        jdbc.update("delete from shelf where shelf_code like ?", z);
        jdbc.update("delete from app_user where user_id in (?, ?)", userId, otherUserId);

        assertThat(count("select count(*) from scan_session where target_area like ?", z)).isZero();
        assertThat(count("select count(*) from shelf where shelf_code like ?", z)).isZero();
        assertThat(count("select count(*) from book where registration_no like ?", z)).isZero();
        assertThat(count("select count(*) from work_task where instruction like ?", z)).isZero();
        assertThat(count("select count(*) from app_user where user_id in (?, ?)", userId, otherUserId)).isZero();
        for (Long id : sessionIds) {
            assertThat(count("select count(*) from scan_session where scan_session_id = ?", id)).isZero();
            assertThat(count("select count(*) from audit_log where entity_type = 'SCAN_SESSION' and entity_id = ?",
                    id)).isZero();
        }
    }

    /** 이 테스트가 만들었거나 만들게 한 감사 로그만 지운다(도서·소재불명·검토·회차 삭제 로그). */
    private void deleteAuditLogs(String books, String z) {
        jdbc.update("delete from audit_log where entity_type = 'BOOK' and entity_id in (" + books + ")", z);
        jdbc.update("delete from audit_log where entity_type = 'MISSING_CANDIDATE' and entity_id in "
                + "(select missing_id from missing_candidate where book_id in (" + books + "))", z);
        for (Long id : sessionIds) {
            jdbc.update("delete from audit_log where entity_type = 'SCAN_SESSION' and entity_id = ?", id);
        }
        for (Long id : reviewIds) {
            jdbc.update("delete from audit_log where entity_type = 'REVIEW' and entity_id = ?", id);
        }
        // API 로 만든 검토의 감사 로그는 관측 ID 로 찾는다.
        for (Long id : observationIds) {
            jdbc.update("delete from audit_log where entity_type = 'REVIEW' and "
                    + "coalesce(after_data, before_data) ->> 'observationId' = ?", String.valueOf(id));
        }
    }

    // ---- 데이터 ----

    /** 지정한 상태의 회차와 WAITING 상태의 점검 대상 서가 shelfCount 개를 만든다. */
    protected Fixture fixture(String status, int shelfCount) {
        String zone = prefix + "-Z" + (++seq);
        Long sessionId = jdbc.queryForObject("insert into scan_session (session_name, target_area, status, "
                + "created_by, started_at, created_at, updated_at) values ('삭제 테스트 회차', ?, ?, ?, now(), "
                + "now(), now()) returning scan_session_id", Long.class, zone, status, userId);
        sessionIds.add(sessionId);
        List<Long> ids = new ArrayList<>();
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < shelfCount; i++) {
            String code = prefix + "-S" + (++seq);
            Long shelfId = insertShelf(code, zone);
            jdbc.update("insert into scan_session_shelf (scan_session_id, shelf_id, scan_status) "
                    + "values (?, ?, 'WAITING')", sessionId, shelfId);
            ids.add(shelfId);
            codes.add(code);
        }
        return new Fixture(sessionId, zone, ids, codes);
    }

    protected Long insertShelf(String code, String zone) {
        return jdbc.queryForObject("insert into shelf (shelf_code, zone, floor_no, is_active, created_at, updated_at) "
                + "values (?, ?, 1, true, now(), now()) returning shelf_id", Long.class, code, zone);
    }

    protected Long insertBook(Long expectedShelfId) {
        String key = prefix + "-" + String.format("%04d", ++seq);
        return jdbc.queryForObject("insert into book (registration_no, title, call_number_raw, classification_no, "
                + "book_symbol, copy_number, expected_shelf_id, lifecycle_status, loan_status, created_at, "
                + "updated_at) values (?, '삭제 테스트 도서', ?, ?, ?, 'c.1', ?, 'NORMAL', 'AVAILABLE', now(), now()) "
                + "returning book_id", Long.class, key, "C" + key + " S" + key, "C" + key, "S" + key, expectedShelfId);
    }

    protected Long insertObservation(Long sessionId, Long shelfId, int order, String analysisStatus, String reason,
                                     Long bookId) {
        Long id = jdbc.queryForObject("insert into book_observation (scan_session_id, detected_shelf_id, "
                + "detected_order, detected_label_raw, book_id, analysis_status, status_reason, received_at) "
                + "values (?, ?, ?, 'label', ?, ?, ?, now()) returning observation_id", Long.class,
                sessionId, shelfId, order, bookId, analysisStatus, reason);
        observationIds.add(id);
        return id;
    }

    protected void insertCandidate(Long observationId, int rank, Long bookId) {
        jdbc.update("insert into observation_match_candidate (observation_id, candidate_rank, book_id, match_reason) "
                + "values (?, ?, ?, 'COPY_MISMATCH')", observationId, rank, bookId);
    }

    protected Long insertReview(Long observationId) {
        Long id = jdbc.queryForObject("insert into review (observation_id, final_status, review_action, reviewer_id, "
                + "reviewed_at) values (?, 'UNIDENTIFIED', 'MARK_UNIDENTIFIED', ?, now()) returning review_id",
                Long.class, observationId, userId);
        reviewIds.add(id);
        return id;
    }

    /** 검토 감사 로그(ReviewService 가 남기는 것과 같은 형식). */
    protected void insertReviewAudit(Long reviewId, Long observationId) {
        jdbc.update("insert into audit_log (actor_id, entity_type, entity_id, action, after_data, created_at) "
                + "values (?, 'REVIEW', ?, 'CREATE', ?::jsonb, now())", userId, reviewId,
                "{\"observationId\": " + observationId + "}");
    }

    protected void insertAssignee(Long sessionId, Long assigneeId) {
        jdbc.update("insert into scan_session_assignee (scan_session_id, user_id, assigned_at) values (?, ?, now())",
                sessionId, assigneeId);
    }

    protected Long insertConditionReport(Long bookId, Long sessionId) {
        return jdbc.queryForObject("insert into book_condition_report (book_id, scan_session_id, reporter_id, "
                + "condition_type, severity, note, reported_at) values (?, ?, ?, 'STAIN', 'LOW', '메모', now()) "
                + "returning condition_report_id", Long.class, bookId, sessionId, userId);
    }

    protected Long insertWorkTask(Long sessionId, Long shelfId, Long bookId) {
        return jdbc.queryForObject("insert into work_task (scan_session_id, shelf_id, book_id, task_type, status, "
                + "assigned_to, instruction, created_at) values (?, ?, ?, 'OCR_REVIEW', 'WAITING', ?, ?, now()) "
                + "returning task_id", Long.class, sessionId, shelfId, bookId, otherUserId, prefix + "-task");
    }

    protected void insertLoan(Long bookId) {
        jdbc.update("insert into loan (book_id, loaned_at, status, created_at, updated_at) "
                + "values (?, now(), 'LOANED', now(), now())", bookId);
    }

    protected void insertMissingCandidate(Long sessionId, Long bookId) {
        jdbc.update("insert into missing_candidate (scan_session_id, book_id, consecutive_missing_count, status, "
                + "created_at) values (?, ?, 1, 'PENDING', now())", sessionId, bookId);
    }

    protected Long insertEvaluation(Long bookId, Long sessionId, Long observationId) {
        return jdbc.queryForObject("insert into book_evaluation (book_id, scan_session_id, observation_id, "
                + "evaluation_type, candidate_status, evaluated_at) values (?, ?, ?, 'BACKEND', 'KEEP', now()) "
                + "returning evaluation_id", Long.class, bookId, sessionId, observationId);
    }

    protected void insertCriterionResult(Long evaluationId) {
        jdbc.update("insert into evaluation_criterion_result (evaluation_id, criterion_type, evaluator_type) "
                + "values (?, 'DEMAND', 'BACKEND')", evaluationId);
    }

    /** 관측 3건(서가별), 후보, 검토, 담당자, 오손·작업 기록이 모두 있는 회차를 만든다. */
    protected Populated populate(String status) {
        Fixture fx = fixture(status, 2);
        Long book = insertBook(fx.shelfIds().get(0));
        Long book2 = insertBook(fx.shelfIds().get(1));
        Long o1 = insertObservation(fx.sessionId(), fx.shelfIds().get(0), 1, "NORMAL", null, book);
        Long o2 = insertObservation(fx.sessionId(), fx.shelfIds().get(0), 2, "REVIEW_REQUIRED", "NO_MATCH", null);
        Long o3 = insertObservation(fx.sessionId(), fx.shelfIds().get(1), 1, "REVIEW_REQUIRED", "NO_MATCH", null);
        insertCandidate(o2, 1, book);
        insertCandidate(o2, 2, book2);
        Long review = insertReview(o3);
        insertReviewAudit(review, o3);
        insertAssignee(fx.sessionId(), otherUserId);
        Long report = insertConditionReport(book, fx.sessionId());
        Long task = insertWorkTask(fx.sessionId(), fx.shelfIds().get(0), book);
        return new Populated(fx, book, book2, List.of(o1, o2, o3), review, report, task);
    }

    protected record Populated(Fixture fx, Long book, Long book2, List<Long> observations, Long review, Long report,
                               Long task) {
    }

    // ---- 요청 ----

    protected RequestPostProcessor as(String role) {
        return jwt().jwt(j -> j.subject(String.valueOf(userId))).authorities(new SimpleGrantedAuthority(role));
    }

    protected RequestPostProcessor librarian() {
        return as("ROLE_LIBRARIAN");
    }

    protected MvcResult deleteSession(Long sessionId) throws Exception {
        return mockMvc.perform(delete("/api/scan-sessions/" + sessionId).with(librarian())).andReturn();
    }

    protected MvcResult deleteSessionAs(Long sessionId, String role) throws Exception {
        return mockMvc.perform(delete("/api/scan-sessions/" + sessionId).with(as(role))).andReturn();
    }

    protected MvcResult createSession(String zone) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sessionName", "삭제 후 새 회차");
        body.put("zone", zone);
        return mockMvc.perform(post("/api/scan-sessions").with(librarian()).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body))).andReturn();
    }

    protected MvcResult saveReview(Long sessionId, Long observationId) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("action", "MARK_UNIDENTIFIED");
        return mockMvc.perform(put("/api/scan-sessions/" + sessionId + "/observations/" + observationId + "/review")
                .with(librarian()).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body))).andReturn();
    }

    protected MvcResult finalizeSession(Long sessionId) throws Exception {
        return mockMvc.perform(post("/api/scan-sessions/" + sessionId + "/finalize").with(librarian())).andReturn();
    }

    protected MvcResult createConditionReport(Long bookId, Long sessionId) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("conditionType", "STAIN");
        body.put("severity", "LOW");
        if (sessionId != null) {
            body.put("scanSessionId", sessionId);
        }
        return mockMvc.perform(post("/api/books/" + bookId + "/condition-reports").with(librarian())
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body))).andReturn();
    }

    /** Vision 결과 수신. 모든 서가가 도서 0권인 요청이다(수신 API 의 락·상태 전이만 확인한다). */
    protected MvcResult receiveEmpty(Fixture fx) throws Exception {
        List<Map<String, Object>> shelves = new ArrayList<>();
        for (String code : fx.shelfCodes()) {
            Map<String, Object> shelf = new LinkedHashMap<>();
            shelf.put("shelfCode", code);
            shelf.put("observations", List.of());
            shelves.add(shelf);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("scanSessionId", fx.sessionId());
        body.put("shelves", shelves);
        return mockMvc.perform(post("/api/vision/observations").header("X-Vision-Api-Key", API_KEY)
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body))).andReturn();
    }

    protected int status(MvcResult result) {
        return result.getResponse().getStatus();
    }

    protected JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    protected void assertError(MvcResult result, int httpStatus, String code) throws Exception {
        assertThat(status(result)).as(result.getResponse().getContentAsString()).isEqualTo(httpStatus);
        assertThat(json(result).get("code").asString()).isEqualTo(code);
    }

    // ---- 조회 ----

    protected long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    protected boolean sessionExists(Long sessionId) {
        return count("select count(*) from scan_session where scan_session_id = ?", sessionId) == 1;
    }

    protected long observationCount(Long sessionId) {
        return count("select count(*) from book_observation where scan_session_id = ?", sessionId);
    }

    /** 회차와 그 종속·독립 데이터의 저장 상태 전체. 삭제가 아무것도 바꾸지 않았음을 비교하는 데 쓴다. */
    protected Map<String, Object> snapshot(Long sessionId) {
        Map<String, Object> snap = new LinkedHashMap<>();
        snap.put("session", jdbc.queryForList("select * from scan_session where scan_session_id = ?", sessionId));
        snap.put("shelves", jdbc.queryForList("select * from scan_session_shelf where scan_session_id = ? "
                + "order by shelf_id", sessionId));
        snap.put("assignees", jdbc.queryForList("select * from scan_session_assignee where scan_session_id = ?",
                sessionId));
        snap.put("observations", jdbc.queryForList("select * from book_observation where scan_session_id = ? "
                + "order by observation_id", sessionId));
        snap.put("candidates", jdbc.queryForList("select c.* from observation_match_candidate c "
                + "join book_observation o on o.observation_id = c.observation_id where o.scan_session_id = ? "
                + "order by c.observation_id, c.candidate_rank", sessionId));
        snap.put("reviews", jdbc.queryForList("select r.* from review r join book_observation o "
                + "on o.observation_id = r.observation_id where o.scan_session_id = ? order by r.review_id",
                sessionId));
        snap.put("conditionReports", jdbc.queryForList("select * from book_condition_report "
                + "where scan_session_id = ? order by condition_report_id", sessionId));
        snap.put("workTasks", jdbc.queryForList("select * from work_task where scan_session_id = ? order by task_id",
                sessionId));
        snap.put("missing", jdbc.queryForList("select * from missing_candidate where scan_session_id = ?", sessionId));
        snap.put("evaluations", jdbc.queryForList("select * from book_evaluation where scan_session_id = ? "
                + "order by evaluation_id", sessionId));
        snap.put("auditLogs", jdbc.queryForList("select * from audit_log where entity_type = 'SCAN_SESSION' "
                + "and entity_id = ?", sessionId));
        return snap;
    }
}
