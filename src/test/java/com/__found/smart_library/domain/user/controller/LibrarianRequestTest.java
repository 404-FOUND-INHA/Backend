package com.__found.smart_library.domain.user.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.__found.smart_library.domain.user.entity.AppUser;
import com.__found.smart_library.domain.user.entity.LibrarianRequestStatus;
import com.__found.smart_library.domain.user.entity.UserRole;
import com.__found.smart_library.domain.user.repository.AppUserRepository;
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
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** 회원가입 역할 신청, 담당 자료실, 사서 권한 승인·반려 API 테스트(롤백). */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class LibrarianRequestTest {

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired AppUserRepository userRepository;

    private final String prefix = "LR" + UUID.randomUUID().toString().substring(0, 8);
    private String zone;
    private Long librarianId;

    @BeforeEach
    void setUp() {
        zone = prefix + "-실";
        jdbc.update("insert into shelf (shelf_code, zone, floor_no, is_active, created_at, updated_at) "
                + "values (?, ?, 1, true, now(), now())", prefix + "-S1", zone);
        jdbc.update("insert into shelf (shelf_code, zone, floor_no, is_active, created_at, updated_at) "
                + "values (?, ?, 1, false, now(), now())", prefix + "-S2", prefix + "-비활성");
        librarianId = userRepository.saveAndFlush(AppUser.builder()
                .email(prefix + "-lib@test.com").passwordHash("hash").name("사서").role(UserRole.LIBRARIAN)
                .build()).getId();
    }

    @Test
    @DisplayName("자료실 목록은 로그인 없이 조회하고 사용 중 서가가 있는 자료실만 나온다")
    void zones_public_activeOnly() throws Exception {
        mockMvc.perform(get("/api/auth/zones"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasItem(zone)))
                .andExpect(jsonPath("$.data", not(hasItem(prefix + "-비활성"))));
    }

    @Test
    @DisplayName("역할을 생략하면 근로생으로 가입하고 사서 신청은 없다")
    void signup_default_studentWorker() throws Exception {
        signup(Map.of("email", prefix + "-a@test.com", "password", "password1", "name", "근로"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.role").value("STUDENT_WORKER"))
                .andExpect(jsonPath("$.data.zone").doesNotExist())
                .andExpect(jsonPath("$.data.librarianRequestStatus").doesNotExist());
    }

    @Test
    @DisplayName("사서를 신청하면 근로생으로 가입하고 승인 대기가 되며 담당 자료실을 저장한다")
    void signup_librarian_pending() throws Exception {
        signup(Map.of("email", prefix + "-b@test.com", "password", "password1", "name", "신청자",
                "requestedRole", "LIBRARIAN", "zone", " " + zone + " "))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.role").value("STUDENT_WORKER"))
                .andExpect(jsonPath("$.data.zone").value(zone))
                .andExpect(jsonPath("$.data.librarianRequestStatus").value("PENDING"))
                .andExpect(jsonPath("$.data.librarianRequestedAt").exists());
    }

    @Test
    @DisplayName("사용 중 서가가 없는 자료실이나 알 수 없는 역할은 400이다")
    void signup_invalidZoneOrRole_400() throws Exception {
        signup(Map.of("email", prefix + "-c@test.com", "password", "password1", "name", "x", "zone", prefix + "-비활성"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("USER_004"));
        signup(Map.of("email", prefix + "-d@test.com", "password", "password1", "name", "x", "requestedRole", "ADMIN"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMON_001"));
        assertThat(userRepository.findByEmail(prefix + "-c@test.com")).isEmpty();
    }

    @Test
    @DisplayName("사서가 승인하면 사서 권한을 얻고 감사 로그가 남으며 대기 목록에서 빠진다")
    void approve_grantsLibrarian() throws Exception {
        Long userId = pendingUser("e");
        mockMvc.perform(get("/api/users/librarian-requests").with(as(librarianId, "ROLE_LIBRARIAN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.id == %d)].librarianRequestStatus", userId).value("PENDING"));

        review(userId, "APPROVE", as(librarianId, "ROLE_LIBRARIAN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("LIBRARIAN"))
                .andExpect(jsonPath("$.data.librarianRequestStatus").value("APPROVED"));

        AppUser user = userRepository.findById(userId).orElseThrow();
        assertThat(user.getLibrarianReviewedBy()).isEqualTo(librarianId);
        assertThat(jdbc.queryForObject("select count(*) from audit_log where entity_type = 'APP_USER' "
                + "and entity_id = ? and actor_id = ?", Long.class, userId, librarianId)).isEqualTo(1);
        mockMvc.perform(get("/api/users/librarian-requests").with(as(librarianId, "ROLE_LIBRARIAN")))
                .andExpect(jsonPath("$.data[?(@.id == %d)]", userId).isEmpty());
    }

    @Test
    @DisplayName("반려하면 역할은 근로생 그대로이고, 처리한 신청을 다시 처리하면 409이다")
    void reject_keepsRole_thenConflict() throws Exception {
        Long userId = pendingUser("f");
        review(userId, "REJECT", as(librarianId, "ROLE_LIBRARIAN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("STUDENT_WORKER"))
                .andExpect(jsonPath("$.data.librarianRequestStatus").value("REJECTED"));
        review(userId, "APPROVE", as(librarianId, "ROLE_LIBRARIAN"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("USER_003"));
        assertThat(userRepository.findById(userId).orElseThrow().getRole()).isEqualTo(UserRole.STUDENT_WORKER);
    }

    @Test
    @DisplayName("근로생은 목록 조회와 승인을 할 수 없고, 미인증은 401, 없는 사용자는 404, 잘못된 값은 400이다")
    void authorizationAndErrors() throws Exception {
        Long userId = pendingUser("g");
        mockMvc.perform(get("/api/users/librarian-requests").with(as(userId, "ROLE_STUDENT_WORKER")))
                .andExpect(status().isForbidden());
        review(userId, "APPROVE", as(userId, "ROLE_STUDENT_WORKER")).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/users/librarian-requests")).andExpect(status().isUnauthorized());
        review(Long.MAX_VALUE, "APPROVE", as(librarianId, "ROLE_LIBRARIAN"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("USER_002"));
        review(userId, "MAYBE", as(librarianId, "ROLE_LIBRARIAN")).andExpect(status().isBadRequest());
        assertThat(userRepository.findById(userId).orElseThrow().getLibrarianRequestStatus())
                .isEqualTo(LibrarianRequestStatus.PENDING);
    }

    private Long pendingUser(String suffix) {
        AppUser user = AppUser.builder().email(prefix + "-" + suffix + "@test.com").passwordHash("hash")
                .name("신청자").role(UserRole.STUDENT_WORKER).build();
        user.requestLibrarian();
        return userRepository.saveAndFlush(user).getId();
    }

    private ResultActions signup(Map<String, String> body) throws Exception {
        return mockMvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private ResultActions review(Long userId, String decision, JwtRequestPostProcessor auth) throws Exception {
        return mockMvc.perform(put("/api/users/{id}/librarian-request", userId).with(auth)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("decision", decision))));
    }

    private static JwtRequestPostProcessor as(Long userId, String role) {
        return jwt().jwt(j -> j.subject(String.valueOf(userId))).authorities(new SimpleGrantedAuthority(role));
    }
}
