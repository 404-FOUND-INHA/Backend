package com.__found.smart_library.domain.book.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.__found.smart_library.domain.user.entity.AppUser;
import com.__found.smart_library.domain.user.entity.UserRole;
import com.__found.smart_library.domain.user.repository.AppUserRepository;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class BookBatchCreateTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;
    private final String prefix = UUID.randomUUID().toString();
    private Long userId;

    @BeforeEach
    void setUp() {
        userId = users.saveAndFlush(AppUser.builder().email(prefix + "@test.com").name("테스트 사서")
                .passwordHash("test").role(UserRole.LIBRARIAN).build()).getId();
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("delete from audit_log where actor_id = ?", userId);
        jdbc.update("delete from book where registration_no like ?", prefix + "%");
        users.deleteById(userId);
    }

    @Test
    void registersAllBooksAndRejectsAnOverlappingRetryAtomically() throws Exception {
        register("ROLE_LIBRARIAN", "A", "B").andExpect(status().isCreated()).andExpect(jsonPath("$.data").value(2));
        register("ROLE_LIBRARIAN", "C", "A").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("BOOK_002"));
        assertThat(jdbc.queryForList("select registration_no from book where registration_no like ?", String.class, prefix + "%"))
                .containsExactlyInAnyOrder(prefix + "A", prefix + "B");
        assertThat(jdbc.queryForObject("select count(*) from audit_log where actor_id = ?", Long.class, userId)).isEqualTo(2);
    }

    @Test
    void requiresLibrarianAndValidBooks() throws Exception {
        register("ROLE_STUDENT_WORKER", "A").andExpect(status().isForbidden());
        register("ROLE_LIBRARIAN").andExpect(status().isBadRequest());
        register("ROLE_LIBRARIAN", "A", "").andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("select count(*) from book where registration_no like ?", Long.class, prefix + "%")).isZero();
    }

    private ResultActions register(String role, String... titles) throws Exception {
        var books = List.of(titles).stream().map(title -> Map.of("registrationNo", prefix + title, "title", title,
                "classificationNo", "005", "bookSymbol", "가1", "callNumberRaw", "005 가1")).toList();
        return mvc.perform(post("/api/books/batch").with(jwt().jwt(j -> j.subject(userId.toString()))
                        .authorities(new SimpleGrantedAuthority(role))).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("books", books))));
    }
}
