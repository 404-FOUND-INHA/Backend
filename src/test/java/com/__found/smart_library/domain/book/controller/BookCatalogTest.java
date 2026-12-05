package com.__found.smart_library.domain.book.controller;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.__found.smart_library.domain.user.entity.AppUser;
import com.__found.smart_library.domain.user.entity.UserRole;
import com.__found.smart_library.domain.user.repository.AppUserRepository;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class BookCatalogTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired AppUserRepository users;
    private final String key = UUID.randomUUID().toString().substring(0, 10);

    @Test
    void filtersBeforePagingAndCountsEachCopyOnce() throws Exception {
        long shelf = shelf(1);
        long first = book("A", shelf);
        long second = book("B", shelf);
        book("C", shelf(2));
        book("D", null);
        long user = users.saveAndFlush(AppUser.builder().email(key + "@test.com").name("사서")
                .passwordHash("test").role(UserRole.LIBRARIAN).build()).getId();
        long old = session(user, "이전");
        long recent = session(user, "최근");
        evaluate(first, old, user, "DISPOSE");
        evaluate(first, recent, user, "HOLD");
        evaluate(second, recent, user, "DISPOSE");
        jdbc.update("update book set loan_status = 'ON_LOAN', published_year = 2024, author = '홍길동' where book_id = ?", first);
        mvc.perform(get("/api/books/statistics").with(jwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rooms[?(@.zone == '" + key + "')].count", containsInAnyOrder(2, 1)))
                .andExpect(jsonPath("$.data.statuses").isArray()).andExpect(jsonPath("$.data.loans").isArray());
        mvc.perform(get("/api/books/catalog").with(jwt()).param("zone", key).param("floorNo", "1")
                        .param("keyword", "홍길동").param("loanStatus", "ON_LOAN").param("category", "0")
                        .param("fromYear", "2024").param("toYear", "2024").param("sort", "YEAR"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.books.totalElements").value(1))
                .andExpect(jsonPath("$.data.books.content[0].id").value(first))
                .andExpect(jsonPath("$.data.books.content[0].loanStatus").value("ON_LOAN"));
        jdbc.update("""
                insert into book_observation(scan_session_id, book_id, detected_shelf_id, detected_order,
                    analysis_status, received_at) values (?, ?, ?, 1, 'NORMAL', now())
                """, recent, first, shelf);

        mvc.perform(get("/api/books/catalog").with(jwt()).param("zone", key).param("floorNo", "1")
                        .param("keyword", "005 %_").param("view", "CANDIDATE").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.counts.total").value(2))
                .andExpect(jsonPath("$.data.counts.candidates").value(1))
                .andExpect(jsonPath("$.data.counts.confirmed").value(1))
                .andExpect(jsonPath("$.data.books.totalElements").value(1))
                .andExpect(jsonPath("$.data.books.content[0].id").value(first))
                .andExpect(jsonPath("$.data.books.content[0].shelfCode").value(key + 1));
        mvc.perform(get("/api/books/catalog").with(jwt()).param("keyword", key).param("size", "2").param("page", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.books.totalElements").value(4))
                .andExpect(jsonPath("$.data.books.content[1].id").value(first));
        mvc.perform(get("/api/books/catalog").with(jwt()).param("keyword", key).param("unassigned", "true"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.counts.total").value(1));
        mvc.perform(get("/api/books/{id}/inspections", first).with(jwt()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.content[0].finalScore").value(85))
                .andExpect(jsonPath("$.data.content[0].sessionName").value("최근"));
    }

    private long shelf(int floor) {
        return jdbc.queryForObject("""
                insert into shelf(shelf_code, zone, floor_no, created_at, updated_at)
                values (?, ?, ?, now(), now()) returning shelf_id
                """, Long.class, key + floor, key, floor);
    }

    private long book(String suffix, Long shelf) {
        return jdbc.queryForObject("""
                insert into book(registration_no, title, call_number_raw, classification_no, book_symbol,
                    current_shelf_id, lifecycle_status, loan_status, created_at, updated_at)
                values (?, '도서', '005 %_', '005', '가', ?, 'NORMAL', 'AVAILABLE', now(), now()) returning book_id
                """, Long.class, key + suffix, shelf);
    }

    private long session(long user, String name) {
        return jdbc.queryForObject("""
                insert into scan_session(session_name, status, created_by, created_at, updated_at, finalized_at)
                values (?, 'COMPLETED', ?, now(), now(), now()) returning scan_session_id
                """, Long.class, name, user);
    }

    private void evaluate(long book, long session, long user, String action) {
        jdbc.update("""
                with added as (
                    insert into book_evaluation(book_id, scan_session_id, evaluation_type, final_score, candidate_status, evaluated_at)
                    values (?, ?, 'BACKEND', 85, 'DISPOSAL_REVIEW', now()) returning *
                )
                insert into disposal_decision(evaluation_id, scan_session_id, book_id, decision, decided_by, decided_at, created_at, updated_at)
                select evaluation_id, scan_session_id, book_id, ?, ?, now(), now(), now() from added
                """, book, session, action, user);
    }
}
