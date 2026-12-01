package com.__found.smart_library.domain.misplacement.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.__found.smart_library.domain.user.entity.AppUser;
import com.__found.smart_library.domain.user.entity.UserRole;
import com.__found.smart_library.domain.user.repository.AppUserRepository;
import jakarta.persistence.EntityManager;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * 오배치 조치(1차 조치) API 와 회차 확정·조치 현황 연동 테스트(롤백). 조치는 REVIEW 회차에서 기록만 하고, 도서 위치는
 * 회차 확정 때 반영된다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class MisplacementDecisionApiTest {

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired AppUserRepository userRepository;
    @Autowired EntityManager entityManager;

    private final String prefix = "MP" + UUID.randomUUID().toString().substring(0, 8);
    private Long userId;
    /** 도서를 발견한 서가(오배치 위치). */
    private Long foundShelf;
    /** 도서의 정상 배치 서가. */
    private Long homeShelf;
    private Long sessionId;
    private int seq;

    @BeforeEach
    void setUp() {
        userId = userRepository.saveAndFlush(AppUser.builder().email(prefix + "@test.com").passwordHash("hash")
                .name("김사서").role(UserRole.LIBRARIAN).build()).getId();
        foundShelf = shelf("N3-04");
        homeShelf = shelf("N3-02");
        sessionId = session("REVIEW");
    }

    @Test
    @DisplayName("REVIEW 회차에서 이동 완료를 저장하면 기록만 남고 도서 위치는 바꾸지 않으며, 조치 이전 상태와 유효 여부를 돌려준다")
    void relocate_recordsOnly() throws Exception {
        Long previousShelf = shelf("N1-01");
        Long bookId = book(homeShelf, previousShelf);
        Long observationId = observation(sessionId, bookId, "MISPLACED", "WRONG_SHELF");

        decide(observationId, "RELOCATED", "  N3-02로 옮김  ", librarian())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.decision").value("RELOCATED"))
                .andExpect(jsonPath("$.data.memo").value("N3-02로 옮김"))
                .andExpect(jsonPath("$.data.observationId").value(observationId))
                .andExpect(jsonPath("$.data.bookId").value(bookId))
                .andExpect(jsonPath("$.data.detectedShelf.shelfCode").value(prefix + "-N3-04"))
                .andExpect(jsonPath("$.data.expectedShelf.shelfCode").value(prefix + "-N3-02"))
                .andExpect(jsonPath("$.data.currentShelf.shelfId").value(previousShelf))
                .andExpect(jsonPath("$.data.decidedByName").value("김사서"))
                .andExpect(jsonPath("$.data.analysisStatus").value("MISPLACED"))
                .andExpect(jsonPath("$.data.statusReason").value("WRONG_SHELF"))
                .andExpect(jsonPath("$.data.reviewFinalStatus").doesNotExist())
                .andExpect(jsonPath("$.data.effective").value(true))
                .andExpect(jsonPath("$.data.invalidReason").doesNotExist());

        assertThat(currentShelf(bookId)).isEqualTo(previousShelf);
        assertThat(jdbc.queryForObject("select count(*) from audit_log where entity_type = 'BOOK' and entity_id = ?",
                Long.class, bookId)).isZero();
        assertThat(audits("CREATE")).isEqualTo(1);

        // 같은 내용으로 다시 저장하면 그대로다.
        decide(observationId, "RELOCATED", "N3-02로 옮김", librarian()).andExpect(status().isOk());
        assertThat(audits("UPDATE")).isZero();
    }

    @Test
    @DisplayName("확정된 회차는 조회만 되고 저장은 409, 수신 전 회차도 409(MISPLACE_001)")
    void decide_onlyInReview() throws Exception {
        Long bookId = book(homeShelf, foundShelf);
        Long observationId = observation(sessionId, bookId, "MISPLACED", "WRONG_SHELF");
        decide(observationId, "RELOCATED", null, librarian()).andExpect(status().isOk());
        jdbc.update("update scan_session set status = 'COMPLETED' where scan_session_id = ?", sessionId);
        entityManager.clear();

        decide(observationId, "HOLD", null, librarian())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MISPLACE_001"));
        mockMvc.perform(get(decisionPath(), sessionId, observationId).with(worker()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.decision").value("RELOCATED"));

        Long inProgress = session("IN_PROGRESS");
        Long other = observation(inProgress, book(homeShelf, foundShelf), "MISPLACED", "WRONG_SHELF");
        decideIn(inProgress, other, "RELOCATED", null, librarian())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MISPLACE_001"));
    }

    @Test
    @DisplayName("오배치가 아닌 관측 409(MISPLACE_002), 정상 배치 서가 없는 도서의 이동 완료 409(MISPLACE_003)")
    void decide_targets() throws Exception {
        decide(observation(sessionId, book(foundShelf, foundShelf), "NORMAL", null), "RELOCATED", null, librarian())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MISPLACE_002"));
        decide(observation(sessionId, null, "REVIEW_REQUIRED", "NO_MATCH"), "RELOCATED", null, librarian())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MISPLACE_002"));

        Long noHome = book(null, foundShelf);
        Long observationId = observation(sessionId, null, "REVIEW_REQUIRED", "NO_MATCH");
        reviewIdentify(observationId, noHome).andExpect(jsonPath("$.data.finalStatus").value("MISPLACED"));
        decide(observationId, "RELOCATED", null, librarian())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MISPLACE_003"));
    }

    @Test
    @DisplayName("검토로 오배치가 된 관측도 조치할 수 있고, 검토 도서를 바꾸면 무효가 되며 원래 도서로 되돌려도 다시 저장하기 전까지 무효다")
    void reviewChanged_invalidates() throws Exception {
        Long bookA = book(homeShelf, null);
        Long bookB = book(homeShelf, null);
        Long observationId = observation(sessionId, null, "REVIEW_REQUIRED", "NO_MATCH");
        reviewIdentify(observationId, bookA).andExpect(jsonPath("$.data.finalStatus").value("MISPLACED"));
        decide(observationId, "RELOCATED", null, librarian())
                .andExpect(jsonPath("$.data.reviewFinalStatus").value("MISPLACED"))
                .andExpect(jsonPath("$.data.effective").value(true));

        reviewIdentify(observationId, bookB).andExpect(status().isOk());
        reviewIdentify(observationId, bookA).andExpect(status().isOk());
        mockMvc.perform(get(decisionPath(), sessionId, observationId).with(worker()))
                .andExpect(jsonPath("$.data.bookId").value(bookA))
                .andExpect(jsonPath("$.data.effective").value(false))
                .andExpect(jsonPath("$.data.invalidReason").value("REVIEW_CHANGED"))
                .andExpect(jsonPath("$.data.invalidatedAt").exists());
        summary().andExpect(jsonPath("$.data.misplaced.remaining").value(1));

        // 사서가 다시 저장하면 지금의 검토 결과 기준으로 유효해진다.
        decide(observationId, "RELOCATED", null, librarian())
                .andExpect(jsonPath("$.data.effective").value(true))
                .andExpect(jsonPath("$.data.invalidatedAt").doesNotExist());
        assertThat(audits("UPDATE")).isEqualTo(2);   // 무효 표시 1회 + 다시 저장 1회
    }

    @Test
    @DisplayName("검토를 취소하거나 정상으로 바꾸면 조치가 무효가 된다")
    void reviewCanceledOrNormal_invalidates() throws Exception {
        Long canceled = observation(sessionId, null, "REVIEW_REQUIRED", "NO_MATCH");
        reviewIdentify(canceled, book(homeShelf, null));
        decide(canceled, "RELOCATED", null, librarian()).andExpect(status().isOk());
        mockMvc.perform(delete("/api/scan-sessions/{s}/observations/{o}/review", sessionId, canceled)
                .with(librarian())).andExpect(status().isOk());
        mockMvc.perform(get(decisionPath(), sessionId, canceled).with(worker()))
                .andExpect(jsonPath("$.data.effective").value(false))
                .andExpect(jsonPath("$.data.invalidReason").value("REVIEW_CANCELED"));

        Long toNormal = observation(sessionId, null, "REVIEW_REQUIRED", "NO_MATCH");
        reviewIdentify(toNormal, book(homeShelf, null));
        decide(toNormal, "RELOCATED", null, librarian()).andExpect(status().isOk());
        reviewIdentify(toNormal, book(foundShelf, null)).andExpect(jsonPath("$.data.finalStatus").value("NORMAL"));
        mockMvc.perform(get(decisionPath(), sessionId, toNormal).with(worker()))
                .andExpect(jsonPath("$.data.invalidReason").value("REVIEW_CHANGED"));
        // 정상이 된 관측은 오배치 수량에 들어가지 않는다.
        summary().andExpect(jsonPath("$.data.misplaced.total").value(0));
    }

    @Test
    @DisplayName("정상 배치 서가가 바뀌면 이동 완료가 무효이고, 보류·판정 오류는 처리 완료가 아니다")
    void expectedShelfChangedOrNotRelocated() throws Exception {
        Long bookId = book(homeShelf, null);
        Long moved = observation(sessionId, bookId, "MISPLACED", "WRONG_SHELF");
        decide(moved, "RELOCATED", null, librarian()).andExpect(status().isOk());
        jdbc.update("update book set expected_shelf_id = ? where book_id = ?", shelf("N9-09"), bookId);
        entityManager.clear();
        mockMvc.perform(get(decisionPath(), sessionId, moved).with(worker()))
                .andExpect(jsonPath("$.data.effective").value(false))
                .andExpect(jsonPath("$.data.invalidReason").value("EXPECTED_SHELF_CHANGED"));

        Long held = observation(sessionId, book(homeShelf, null), "MISPLACED", "WRONG_SHELF");
        decide(held, "HOLD", null, librarian())
                .andExpect(jsonPath("$.data.effective").value(false))
                .andExpect(jsonPath("$.data.invalidReason").value("NOT_RELOCATED"));
        summary().andExpect(jsonPath("$.data.misplaced.total").value(2))
                .andExpect(jsonPath("$.data.misplaced.relocated").value(0));
    }

    @Test
    @DisplayName("조치 현황은 검토·오배치(자동+검토 결과) 전체/완료/미처리와 확정 가능 여부를 세고, 미처리가 있으면 확정이 409(SCAN_013)다")
    void summaryAndFinalize() throws Exception {
        Long autoBook = book(homeShelf, foundShelf);
        Long auto = observation(sessionId, autoBook, "MISPLACED", "WRONG_SHELF");
        Long reviewedBook = book(homeShelf, null);
        Long reviewed = observation(sessionId, null, "REVIEW_REQUIRED", "NO_MATCH");
        Long normalBook = book(foundShelf, null);
        observation(sessionId, normalBook, "NORMAL", null);

        summary().andExpect(jsonPath("$.data.status").value("REVIEW"))
                .andExpect(jsonPath("$.data.review.total").value(1))
                .andExpect(jsonPath("$.data.review.remaining").value(1))
                .andExpect(jsonPath("$.data.misplaced.total").value(1))
                .andExpect(jsonPath("$.data.finalizable").value(false));
        finalizeSession().andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SCAN_010"));

        reviewIdentify(reviewed, reviewedBook);
        summary().andExpect(jsonPath("$.data.review.remaining").value(0))
                .andExpect(jsonPath("$.data.misplaced.total").value(2))
                .andExpect(jsonPath("$.data.misplaced.remaining").value(2));
        finalizeSession().andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SCAN_013"));

        decide(auto, "RELOCATED", null, librarian());
        decide(reviewed, "RELOCATED", null, librarian());
        summary().andExpect(jsonPath("$.data.misplaced.relocated").value(2))
                .andExpect(jsonPath("$.data.misplaced.remaining").value(0))
                .andExpect(jsonPath("$.data.finalizable").value(true));
        assertThat(currentShelf(autoBook)).isEqualTo(foundShelf);   // 확정 전에는 그대로

        finalizeSession().andExpect(status().isOk()).andExpect(jsonPath("$.data.summary.relocated").value(2));
        entityManager.flush();   // 롤백 테스트라 커밋 대신 도서 변경을 DB 에 내보낸 뒤 JDBC 로 확인한다.
        entityManager.clear();
        assertThat(currentShelf(autoBook)).isEqualTo(homeShelf);
        assertThat(currentShelf(reviewedBook)).isEqualTo(homeShelf);
        assertThat(currentShelf(normalBook)).isEqualTo(foundShelf);
        // 최초 자동 분석 결과는 그대로다.
        assertThat(jdbc.queryForObject("select analysis_status from book_observation where observation_id = ?",
                String.class, auto)).isEqualTo("MISPLACED");
        summary().andExpect(jsonPath("$.data.status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.finalizable").value(false));
    }

    @Test
    @DisplayName("미확정 회차를 삭제하면 오배치 조치도 함께 지워지고 도서는 그대로다")
    void deleteSession_removesDecisions() throws Exception {
        Long bookId = book(homeShelf, foundShelf);
        Long observationId = observation(sessionId, bookId, "MISPLACED", "WRONG_SHELF");
        decide(observationId, "RELOCATED", null, librarian()).andExpect(status().isOk());

        mockMvc.perform(delete("/api/scan-sessions/{id}", sessionId).with(librarian())).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select count(*) from misplacement_decision where scan_session_id = ?",
                Long.class, sessionId)).isZero();
        assertThat(currentShelf(bookId)).isEqualTo(foundShelf);
    }

    @Test
    @DisplayName("다른 회차의 관측 404, 잘못된 조치·긴 메모 400, 근로생 저장 403, 목록은 발견 서가로 거르고 근로생도 조회한다")
    void errorsAndList() throws Exception {
        Long other = shelf("N1-01");
        Long a = observation(sessionId, book(homeShelf, foundShelf), "MISPLACED", "WRONG_SHELF");
        Long b = observationAt(sessionId, book(homeShelf, other), "MISPLACED", other);
        decideIn(session("REVIEW"), a, "HOLD", null, librarian())
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SCAN_008"));
        decide(a, "MOVE", null, librarian()).andExpect(status().isBadRequest());
        decide(a, "HOLD", "x".repeat(501), librarian()).andExpect(status().isBadRequest());
        decide(a, "HOLD", null, worker()).andExpect(status().isForbidden());

        mockMvc.perform(get(decisionPath(), sessionId, a).with(worker()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").doesNotExist());
        decide(a, "HOLD", null, librarian());
        decide(b, "RELOCATED", null, librarian());
        mockMvc.perform(get("/api/scan-sessions/{s}/misplacement-decisions", sessionId).with(worker()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2));
        mockMvc.perform(get("/api/scan-sessions/{s}/misplacement-decisions", sessionId).with(worker())
                        .param("shelfId", String.valueOf(other)))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].observationId").value(b));
        mockMvc.perform(get("/api/scan-sessions/{s}/action-summary", Long.MAX_VALUE).with(worker()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/scan-sessions/{s}/misplacement-decisions", sessionId))
                .andExpect(status().isUnauthorized());
    }

    private Long shelf(String code) {
        return jdbc.queryForObject("insert into shelf (shelf_code, zone, floor_no, is_active, created_at, updated_at) "
                + "values (?, ?, 3, true, now(), now()) returning shelf_id", Long.class, prefix + "-" + code,
                prefix + "-Z");
    }

    private Long session(String status) {
        return jdbc.queryForObject("insert into scan_session (session_name, target_area, status, created_by, "
                + "created_at, updated_at) values ('오배치 조치 테스트', ?, ?, ?, now(), now()) "
                + "returning scan_session_id", Long.class, prefix + "-Z", status, userId);
    }

    private Long book(Long expectedShelf, Long currentShelf) {
        seq++;
        return jdbc.queryForObject("insert into book (registration_no, title, call_number_raw, classification_no, "
                + "book_symbol, expected_shelf_id, current_shelf_id, lifecycle_status, loan_status, total_loan_count, "
                + "created_at, updated_at, version) values (?, ?, '005.74 김12ㄷ', '005.74', '김12ㄷ', ?, ?, 'NORMAL', "
                + "'AVAILABLE', 0, now(), now(), 0) returning book_id", Long.class, prefix + "-B" + seq,
                prefix + "-도서" + seq, expectedShelf, currentShelf);
    }

    private Long observation(Long session, Long bookId, String status, String reason) {
        seq++;
        return jdbc.queryForObject("insert into book_observation (scan_session_id, book_id, detected_shelf_id, "
                + "detected_order, analysis_status, status_reason, received_at) values (?, ?, ?, ?, ?, ?, now()) "
                + "returning observation_id", Long.class, session, bookId, foundShelf, seq, status, reason);
    }

    private Long observationAt(Long session, Long bookId, String status, Long shelfId) {
        seq++;
        return jdbc.queryForObject("insert into book_observation (scan_session_id, book_id, detected_shelf_id, "
                + "detected_order, analysis_status, received_at) values (?, ?, ?, ?, ?, now()) "
                + "returning observation_id", Long.class, session, bookId, shelfId, seq, status);
    }

    /** 검토 API 로 도서를 확정한다(오배치 조치 무효화 연동을 거치도록). */
    private ResultActions reviewIdentify(Long observationId, Long bookId) throws Exception {
        return mockMvc.perform(put("/api/scan-sessions/{s}/observations/{o}/review", sessionId, observationId)
                .with(librarian()).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("action", "IDENTIFY_BOOK", "finalBookId", bookId))));
    }

    private ResultActions summary() throws Exception {
        return mockMvc.perform(get("/api/scan-sessions/{s}/action-summary", sessionId).with(worker()))
                .andExpect(status().isOk());
    }

    private ResultActions finalizeSession() throws Exception {
        return mockMvc.perform(post("/api/scan-sessions/{s}/finalize", sessionId).with(librarian()));
    }

    private Long currentShelf(Long bookId) {
        return jdbc.queryForObject("select current_shelf_id from book where book_id = ?", Long.class, bookId);
    }

    private long audits(String action) {
        return jdbc.queryForObject("select count(*) from audit_log a join misplacement_decision d on d.decision_id = "
                + "a.entity_id join book b on b.book_id = d.book_id where a.entity_type = 'MISPLACEMENT_DECISION' "
                + "and a.action = ? and b.registration_no like ?", Long.class, action, prefix + "%");
    }

    private static String decisionPath() {
        return "/api/scan-sessions/{s}/observations/{o}/misplacement-decision";
    }

    private ResultActions decide(Long observationId, String decision, String memo, RequestPostProcessor auth)
            throws Exception {
        return decideIn(sessionId, observationId, decision, memo, auth);
    }

    private ResultActions decideIn(Long session, Long observationId, String decision, String memo,
                                   RequestPostProcessor auth) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("decision", decision);
        body.put("memo", memo);
        return mockMvc.perform(put(decisionPath(), session, observationId).with(auth)
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)));
    }

    private RequestPostProcessor librarian() {
        return jwt().jwt(j -> j.subject(String.valueOf(userId))).authorities(new SimpleGrantedAuthority("ROLE_LIBRARIAN"));
    }

    private RequestPostProcessor worker() {
        return jwt().jwt(j -> j.subject(String.valueOf(userId)))
                .authorities(new SimpleGrantedAuthority("ROLE_STUDENT_WORKER"));
    }
}
