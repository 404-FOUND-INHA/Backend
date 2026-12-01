package com.__found.smart_library.domain.misplacement.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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

/** 오배치 조치 저장·조회 API 테스트(롤백). */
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
        sessionId = session("COMPLETED");
    }

    @Test
    @DisplayName("이동 완료로 저장하면 도서의 현재 서가를 정상 배치 서가로 바꾸고 조치·도서 변경을 감사 로그에 남긴다")
    void relocate() throws Exception {
        Long bookId = book(homeShelf, foundShelf);
        Long observationId = observation(sessionId, bookId, "MISPLACED");

        decide(observationId, "RELOCATED", "  N3-02로 옮김  ", librarian())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.decision").value("RELOCATED"))
                .andExpect(jsonPath("$.data.memo").value("N3-02로 옮김"))
                .andExpect(jsonPath("$.data.observationId").value(observationId))
                .andExpect(jsonPath("$.data.sessionId").value(sessionId))
                .andExpect(jsonPath("$.data.bookId").value(bookId))
                .andExpect(jsonPath("$.data.detectedShelf.shelfCode").value(prefix + "-N3-04"))
                .andExpect(jsonPath("$.data.expectedShelf.shelfCode").value(prefix + "-N3-02"))
                .andExpect(jsonPath("$.data.currentShelf.shelfId").value(homeShelf))
                .andExpect(jsonPath("$.data.decidedBy").value(userId))
                .andExpect(jsonPath("$.data.decidedByName").value("김사서"));

        assertThat(currentShelf(bookId)).isEqualTo(homeShelf);
        assertThat(audits("MISPLACEMENT_DECISION", "CREATE")).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from audit_log where entity_type = 'BOOK' and entity_id = ? "
                + "and action = 'UPDATE' and after_data ->> 'currentShelfId' = ?", Long.class, bookId,
                String.valueOf(homeShelf))).isEqualTo(1);
    }

    @Test
    @DisplayName("이동 완료를 다른 조치로 바꾸면 발견 서가로 되돌리고, 같은 조치·메모로 다시 저장하면 그대로다")
    void changeFromRelocated_undoesMove() throws Exception {
        Long bookId = book(homeShelf, foundShelf);
        Long observationId = observation(sessionId, bookId, "MISPLACED");
        decide(observationId, "RELOCATED", null, librarian()).andExpect(status().isOk());

        decide(observationId, "FALSE_DETECTION", "원래 이 서가 도서", librarian())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.decision").value("FALSE_DETECTION"))
                .andExpect(jsonPath("$.data.currentShelf.shelfId").value(foundShelf));
        assertThat(currentShelf(bookId)).isEqualTo(foundShelf);

        decide(observationId, "FALSE_DETECTION", "원래 이 서가 도서", librarian()).andExpect(status().isOk());
        assertThat(audits("MISPLACEMENT_DECISION", "UPDATE")).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from misplacement_decision where observation_id = ?",
                Long.class, observationId)).isEqualTo(1);
    }

    @Test
    @DisplayName("이동 완료 뒤 도서가 다른 서가로 바뀌었으면 조치를 바꿔도 위치를 되돌리지 않는다")
    void changeFromRelocated_keepsNewerLocation() throws Exception {
        Long other = shelf("N1-01");
        Long bookId = book(homeShelf, foundShelf);
        Long observationId = observation(sessionId, bookId, "MISPLACED");
        decide(observationId, "RELOCATED", null, librarian()).andExpect(status().isOk());
        moveBookElsewhere(bookId, other);

        decide(observationId, "HOLD", null, librarian()).andExpect(status().isOk());
        assertThat(currentShelf(bookId)).isEqualTo(other);
    }

    @Test
    @DisplayName("이동 완료 뒤 다른 서가를 거쳐 다시 옮긴 서가로 돌아왔어도, 그 사이 바뀌었으면 되돌리지 않는다")
    void changeFromRelocated_keepsLocationConfirmedAgain() throws Exception {
        Long other = shelf("N1-01");
        Long bookId = book(homeShelf, foundShelf);
        Long observationId = observation(sessionId, bookId, "MISPLACED");
        decide(observationId, "RELOCATED", null, librarian()).andExpect(status().isOk());
        moveBookElsewhere(bookId, other);
        moveBookElsewhere(bookId, homeShelf);

        decide(observationId, "HOLD", null, librarian()).andExpect(status().isOk());
        assertThat(currentShelf(bookId)).isEqualTo(homeShelf);
    }

    @Test
    @DisplayName("이동 완료 뒤 정상 배치 서가가 바뀌어 메모만 고쳐도, 나중에 조치를 바꿀 때 새 위치를 덮어쓰지 않는다")
    void memoOnlyUpdateAfterExpectedShelfChanged_keepsLocation() throws Exception {
        Long other = shelf("N1-01");
        Long bookId = book(homeShelf, foundShelf);
        Long observationId = observation(sessionId, bookId, "MISPLACED");
        decide(observationId, "RELOCATED", null, librarian()).andExpect(status().isOk());
        jdbc.update("update book set expected_shelf_id = ?, current_shelf_id = ?, version = version + 1 "
                + "where book_id = ?", other, other, bookId);
        entityManager.clear();

        decide(observationId, "RELOCATED", "메모 수정", librarian())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.expectedShelf.shelfId").value(other));
        decide(observationId, "HOLD", null, librarian()).andExpect(status().isOk());
        assertThat(currentShelf(bookId)).isEqualTo(other);
    }

    @Test
    @DisplayName("같은 도서의 다른 관측이 이동 완료로 남아 있으면, 한쪽 조치를 바꿔도 도서를 되돌리지 않는다")
    void otherRelocatedDecisionForSameBook_keepsLocation() throws Exception {
        Long bookId = book(homeShelf, foundShelf);
        Long first = observation(sessionId, bookId, "MISPLACED");
        Long laterSession = session("COMPLETED");
        Long second = observation(laterSession, bookId, "MISPLACED");
        decide(first, "RELOCATED", null, librarian()).andExpect(status().isOk());
        decideIn(laterSession, second, "RELOCATED", null, librarian()).andExpect(status().isOk());

        decide(first, "HOLD", null, librarian()).andExpect(status().isOk());
        assertThat(currentShelf(bookId)).isEqualTo(homeShelf);

        // 남은 이동 완료 조치를 바꿔도, 그 조치는 도서를 옮긴 적이 없으므로 위치는 그대로다.
        decideIn(laterSession, second, "HOLD", null, librarian()).andExpect(status().isOk());
        assertThat(currentShelf(bookId)).isEqualTo(homeShelf);
    }

    @Test
    @DisplayName("사서 검토로 오배치가 된 관측도 조치할 수 있고, 보류는 도서를 바꾸지 않는다")
    void reviewedMisplaced_hold() throws Exception {
        Long bookId = book(homeShelf, foundShelf);
        Long observationId = observation(sessionId, null, "REVIEW_REQUIRED");
        review(observationId, bookId, "MISPLACED");

        decide(observationId, "HOLD", null, librarian())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bookId").value(bookId))
                .andExpect(jsonPath("$.data.decision").value("HOLD"));
        assertThat(currentShelf(bookId)).isEqualTo(foundShelf);
    }

    @Test
    @DisplayName("확정 전 회차 409, 오배치가 아닌 관측 409, 정상 배치 서가 없음 409, 위치가 바뀐 도서의 이동 완료 409")
    void decide_conflicts() throws Exception {
        Long openSession = session("REVIEW");
        Long b1 = book(homeShelf, foundShelf);
        decideIn(openSession, observation(openSession, b1, "MISPLACED"), "RELOCATED", null, librarian())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MISPLACE_001"));

        Long b2 = book(foundShelf, foundShelf);
        decide(observation(sessionId, b2, "NORMAL"), "HOLD", null, librarian())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MISPLACE_002"));
        Long unreviewed = observation(sessionId, null, "REVIEW_REQUIRED");
        decide(unreviewed, "HOLD", null, librarian())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MISPLACE_002"));

        Long b3 = book(null, foundShelf);
        Long noHome = observation(sessionId, null, "REVIEW_REQUIRED");
        review(noHome, b3, "MISPLACED");
        decide(noHome, "RELOCATED", null, librarian())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MISPLACE_003"));
        decide(noHome, "HOLD", null, librarian()).andExpect(status().isOk());

        Long b4 = book(homeShelf, shelf("N9-09"));
        decide(observation(sessionId, b4, "MISPLACED"), "RELOCATED", null, librarian())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MISPLACE_004"));
        assertThat(currentShelf(b4)).isNotEqualTo(homeShelf);
    }

    @Test
    @DisplayName("다른 회차의 관측 404, 잘못된 조치·긴 메모 400, 근로생 403")
    void decide_errors() throws Exception {
        Long bookId = book(homeShelf, foundShelf);
        Long observationId = observation(sessionId, bookId, "MISPLACED");
        Long otherSession = session("COMPLETED");
        mockMvc.perform(put("/api/scan-sessions/{s}/observations/{o}/misplacement-decision", otherSession,
                        observationId).with(librarian()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"HOLD\"}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SCAN_008"));
        decide(observationId, "MOVE", null, librarian()).andExpect(status().isBadRequest());
        decide(observationId, "HOLD", "x".repeat(501), librarian()).andExpect(status().isBadRequest());
        decide(observationId, "HOLD", null, worker()).andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("select count(*) from misplacement_decision where observation_id = ?",
                Long.class, observationId)).isZero();
    }

    @Test
    @DisplayName("관측별 조회는 조치 전 null 이고, 목록은 발견 서가로 거르며 근로생도 조회할 수 있다")
    void getAndList() throws Exception {
        Long other = shelf("N1-01");
        Long a = observation(sessionId, book(homeShelf, foundShelf), "MISPLACED");
        Long b = observationAt(sessionId, book(homeShelf, other), "MISPLACED", other);
        String path = "/api/scan-sessions/{s}/observations/{o}/misplacement-decision";

        mockMvc.perform(get(path, sessionId, a).with(worker()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").doesNotExist());
        decide(a, "HOLD", null, librarian());
        decide(b, "RELOCATED", null, librarian());
        mockMvc.perform(get(path, sessionId, a).with(worker()))
                .andExpect(jsonPath("$.data.decision").value("HOLD"));
        mockMvc.perform(get(path, sessionId, Long.MAX_VALUE).with(worker())).andExpect(status().isNotFound());

        mockMvc.perform(get("/api/scan-sessions/{s}/misplacement-decisions", sessionId).with(worker()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2));
        mockMvc.perform(get("/api/scan-sessions/{s}/misplacement-decisions", sessionId).with(worker())
                        .param("shelfId", String.valueOf(other)))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].observationId").value(b));
        mockMvc.perform(get("/api/scan-sessions/{s}/misplacement-decisions", Long.MAX_VALUE).with(worker()))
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

    private Long observation(Long session, Long bookId, String status) {
        return observationAt(session, bookId, status, foundShelf);
    }

    private Long observationAt(Long session, Long bookId, String status, Long shelfId) {
        seq++;
        return jdbc.queryForObject("insert into book_observation (scan_session_id, book_id, detected_shelf_id, "
                + "detected_order, analysis_status, received_at) values (?, ?, ?, ?, ?, now()) "
                + "returning observation_id", Long.class, session, bookId, shelfId, seq, status);
    }

    private void review(Long observationId, Long bookId, String finalStatus) {
        jdbc.update("insert into review (observation_id, final_book_id, final_status, review_action, reviewer_id, "
                + "reviewed_at) values (?, ?, ?, 'IDENTIFY_BOOK', ?, now())", observationId, bookId, finalStatus,
                userId);
    }

    /** 다른 점검 확정·수정으로 도서 위치가 바뀐 상황(도서 version 도 오른다). */
    private void moveBookElsewhere(Long bookId, Long shelfId) {
        jdbc.update("update book set current_shelf_id = ?, version = version + 1 where book_id = ?", shelfId, bookId);
        entityManager.clear(); // 같은 트랜잭션에 남은 도서 캐시 대신 바뀐 값을 읽게 한다(실제로는 요청마다 트랜잭션이 다르다).
    }

    private Long currentShelf(Long bookId) {
        return jdbc.queryForObject("select current_shelf_id from book where book_id = ?", Long.class, bookId);
    }

    private long audits(String entityType, String action) {
        return jdbc.queryForObject("select count(*) from audit_log a join misplacement_decision d on d.decision_id = "
                + "a.entity_id join book b on b.book_id = d.book_id where a.entity_type = ? and a.action = ? "
                + "and b.registration_no like ?", Long.class, entityType, action, prefix + "%");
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
        return mockMvc.perform(put("/api/scan-sessions/{s}/observations/{o}/misplacement-decision", session,
                        observationId).with(auth)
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
