package com.__found.smart_library.domain.book.repository;

import com.__found.smart_library.domain.book.dto.BookCatalog;
import com.__found.smart_library.global.exception.BusinessException;
import com.__found.smart_library.global.exception.ErrorCode;
import com.__found.smart_library.global.response.PageResponse;
import java.util.HashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class BookCatalogRepository {
    private final JdbcClient jdbc;
    private final BookRepository books;

    // 한 권의 여러 회차 중 완료된 최신 종합 평가와 그 평가에 대한 조치만 집계한다.
    // 자동 평가 도입 전에 실행 이력이 없는 회차도 포함한다.
    private static final String CATALOG = """
            with latest_run as (
                select distinct on (scan_session_id) scan_session_id, status
                from evaluation_run order by scan_session_id, run_id desc
            ), latest as (
                select distinct on (e.book_id) e.book_id, e.evaluation_id, e.candidate_status, e.evaluated_at
                from book_evaluation e
                join scan_session ss on ss.scan_session_id = e.scan_session_id and ss.status = 'COMPLETED'
                left join latest_run r on r.scan_session_id = e.scan_session_id
                where e.evaluation_type = 'BACKEND' and (r.status is null or r.status = 'COMPLETED')
                order by e.book_id, e.evaluated_at desc, e.evaluation_id desc
            ), catalog as (
                select b.book_id as id, b.title, b.registration_no, b.call_number_raw, b.copy_number,
                       b.lifecycle_status, b.loan_status, b.published_year, s.shelf_code, e.evaluated_at,
                       case when d.decision = 'DISPOSE' then 'CONFIRMED'
                            when e.candidate_status = 'DISPOSAL_REVIEW' and b.lifecycle_status <> 'DISPOSED'
                                 and (d.decision is null or d.decision = 'HOLD') then 'CANDIDATE'
                       end as disposal
                from book b
                left join shelf s on s.shelf_id = b.current_shelf_id
                left join latest e on e.book_id = b.book_id
                left join disposal_decision d on d.evaluation_id = e.evaluation_id
                where true
            """;

    private static final String COUNTS = """
            select count(*) as total, count(*) filter (where disposal = 'CANDIDATE') as candidates,
                   count(*) filter (where disposal = 'CONFIRMED') as confirmed, max(evaluated_at) as evaluated_at
            from catalog
            """;

    public BookCatalog.Statistics statistics() {
        var counts = jdbc.sql(CATALOG + ") " + COUNTS).query(BookCatalog.Counts.class).single();
        var statuses = jdbc.sql("select lifecycle_status as status, count(*) as count from book group by lifecycle_status")
                .query(BookCatalog.Distribution.class).list();
        var loans = jdbc.sql("select loan_status as status, count(*) as count from book group by loan_status")
                .query(BookCatalog.Distribution.class).list();
        // 자료실 정보가 없는 서가는 서가별로, 아직 배치하지 않은 도서는 한 그룹으로 표시한다.
        var rooms = jdbc.sql("""
                select s.zone, s.floor_no, case when s.zone is null then s.shelf_id end as shelf_id,
                       case when s.zone is null then s.shelf_code end as shelf_code, count(*) as count
                from book b left join shelf s on s.shelf_id = b.current_shelf_id
                group by 1, 2, 3, 4 order by count desc, 1, 2, 3
                """).query(BookCatalog.Room.class).list();
        return new BookCatalog.Statistics(counts, statuses, loans, rooms);
    }

    public BookCatalog list(BookCatalog.Filter filter, BookCatalog.View view, BookCatalog.Sort sort, int page, int size) {
        Map<String, Object> params = new HashMap<>();
        StringBuilder sql = new StringBuilder(CATALOG);
        if (filter.keyword() != null && !filter.keyword().isBlank()) {
            sql.append("""
                     and (position(lower(:term) in lower(b.title)) > 0
                       or position(lower(:term) in lower(b.author)) > 0
                       or position(lower(:term) in lower(b.publisher)) > 0
                       or position(lower(:term) in lower(b.isbn)) > 0
                       or position(lower(:term) in lower(b.registration_no)) > 0
                       or position(lower(:term) in lower(concat_ws(' ', b.call_number_raw, b.copy_number))) > 0)
                    """);
            params.put("term", filter.keyword().strip());
        }
        if (filter.zone() != null && !filter.zone().isBlank()) {
            sql.append(" and s.zone = :zone and s.floor_no is not distinct from cast(:floor as integer)");
            params.put("zone", filter.zone());
            params.put("floor", filter.floorNo());
        }
        if (Boolean.TRUE.equals(filter.unassigned())) {
            sql.append(" and b.current_shelf_id is null");
        } else if (filter.shelfId() != null) {
            sql.append(" and b.current_shelf_id = :shelf");
            params.put("shelf", filter.shelfId());
        }
        if (filter.lifecycleStatus() != null) {
            sql.append(" and b.lifecycle_status = :status");
            params.put("status", filter.lifecycleStatus().name());
        }
        if (filter.loanStatus() != null) {
            sql.append(" and b.loan_status = :loan");
            params.put("loan", filter.loanStatus().name());
        }
        if (filter.category() != null) {
            sql.append(" and left(b.classification_no, 1) = :category");
            params.put("category", filter.category());
        }
        if (filter.fromYear() != null) {
            sql.append(" and b.published_year >= :fromYear");
            params.put("fromYear", filter.fromYear());
        }
        if (filter.toYear() != null) {
            sql.append(" and b.published_year <= :toYear");
            params.put("toYear", filter.toYear());
        }
        sql.append(") ");
        var counts = jdbc.sql(sql + COUNTS).params(params).query(BookCatalog.Counts.class).single();
        sql.append("""
                select id, title, registration_no, call_number_raw, copy_number, lifecycle_status,
                       loan_status, published_year, shelf_code, disposal from catalog
                """);
        if (view != BookCatalog.View.ALL) {
            sql.append(" where disposal = :view");
            params.put("view", view.name());
        }
        sql.append(switch (sort) {
            case RECENT -> " order by id desc";
            case TITLE -> " order by title, id";
            case CALL_NUMBER -> " order by call_number_raw, copy_number nulls first, id";
            case YEAR -> " order by published_year desc nulls last, id desc";
        });
        return new BookCatalog(counts, page(sql.toString(), params, page, size, counts.sizeOf(view), BookCatalog.Item.class));
    }

    private static final String INSPECTIONS = """
            with findings as (
                select o.scan_session_id, o.detected_at, o.detected_shelf_id as shelf_id,
                       case when m.decision = 'RELOCATED' and m.invalidated_at is null then 'RELOCATED'
                            else coalesce(r.final_status, o.analysis_status) end as result
                from book_observation o
                left join review r on r.observation_id = o.observation_id
                left join misplacement_decision m on m.observation_id = o.observation_id and m.book_id = :id
                where (o.book_id = :id and o.analysis_status in ('NORMAL','MISPLACED'))
                   or (r.final_book_id = :id and r.final_status in ('NORMAL','MISPLACED'))
                union all
                select scan_session_id, created_at, expected_shelf_id, status
                from missing_candidate where book_id = :id
            )
            select ss.scan_session_id as session_id, ss.session_name,
                   coalesce(f.detected_at, ss.finalized_at, ss.started_at, ss.created_at) as inspected_at,
                   s.shelf_code, f.result, e.final_score, e.evaluated_at
            from findings f
            join scan_session ss on ss.scan_session_id = f.scan_session_id
            left join shelf s on s.shelf_id = f.shelf_id
            left join book_evaluation e on e.scan_session_id = ss.scan_session_id
                 and e.book_id = :id and e.evaluation_type = 'BACKEND'
            """;

    public PageResponse<BookCatalog.Inspection> inspections(Long bookId, int page, int size) {
        if (!books.existsById(bookId)) throw new BusinessException(ErrorCode.BOOK_NOT_FOUND);
        Map<String, Object> params = Map.of("id", bookId);
        long total = jdbc.sql("select count(*) from (" + INSPECTIONS + ") history")
                .params(params).query(Long.class).single();
        return page(INSPECTIONS + " order by inspected_at desc, session_id desc", params, page, size, total,
                BookCatalog.Inspection.class);
    }

    private <T> PageResponse<T> page(String sql, Map<String, Object> params, int page, int size, long total, Class<T> type) {
        int index = Math.max(0, page);
        int limit = Math.min(100, Math.max(1, size));
        var items = jdbc.sql(sql + " limit :limit offset :offset").params(params)
                .param("limit", limit).param("offset", (long) index * limit).query(type).list();
        return new PageResponse<>(items, index, limit, total, (int) Math.ceil((double) total / limit));
    }
}
