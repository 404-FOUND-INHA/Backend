package com.__found.smart_library.domain.observation.service;

import com.__found.smart_library.domain.book.entity.LifecycleStatus;
import com.__found.smart_library.domain.book.repository.BookMatchInfo;
import com.__found.smart_library.global.exception.BusinessException;
import com.__found.smart_library.global.exception.ErrorCode;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@RequiredArgsConstructor
public class VisionCatalog {
    private final JdbcTemplate db;
    private final ObjectMapper json;

    public record Entry(int ref, String title, String author, String publisher, Integer publishedYear,
                        String callNumberRaw, String copyNumber, String isbn) {}
    public record Snapshot(String catalogVersion, String savedHash, List<Entry> books) {}
    private record Job(long shelfId, String savedHash) {}
    private record Row(BookMatchInfo info, Entry entry) {}

    @Transactional(readOnly = true)
    public Snapshot prepare(long sessionId, String code, String token) {
        var job = db.query("""
                select j.shelf_id, c.image_sha256
                from device_capture_job j
                join scan_session s on s.scan_session_id=j.session_id
                join scan_session_shelf ss on ss.scan_session_id=j.session_id and ss.shelf_id=j.shelf_id
                left join vision_capture c on c.scan_session_id=j.session_id and c.shelf_id=j.shelf_id
                where j.session_id=? and j.shelf_code=? and j.upload_token::text=?
                and ((j.phase='CLAIMED' and j.expires_at>clock_timestamp() and s.status='IN_PROGRESS'
                      and ss.scan_status='WAITING' and c.scan_session_id is null)
                  or (j.phase in ('CLAIMED','SAVED') and ss.scan_status='RESULT_RECEIVED'
                      and c.scan_session_id is not null))
                """, (rs, i) -> new Job(rs.getLong(1), rs.getString(2)), sessionId, code, token)
                .stream().findFirst().orElseThrow(() -> new BusinessException(ErrorCode.SCAN_RESULT_NOT_RECEIVABLE));
        if (job.savedHash() != null) return new Snapshot(null, job.savedHash(), List.of());
        var rows = rows(job.shelfId(), false);
        return new Snapshot(version(rows), null, rows.stream().map(Row::entry).toList());
    }

    List<List<BookMatchInfo>> resolve(long shelfId, String version, List<List<Integer>> refs) {
        var rows = rows(shelfId, true);
        if (!version(rows).equals(version)) {
            throw new BusinessException(ErrorCode.SCAN_RESULT_CONFLICT, "촬영 중 서가 목록이 변경되었습니다.");
        }
        var matches = new ArrayList<List<BookMatchInfo>>();
        for (var group : refs) {
            if (new HashSet<>(group).size() != group.size()
                    || group.stream().anyMatch(ref -> ref < 1 || ref > rows.size())) {
                throw new BusinessException(ErrorCode.INVALID_INPUT, "도서 후보 번호가 잘못되었습니다.");
            }
            matches.add(group.stream().map(ref -> rows.get(ref - 1).info()).toList());
        }
        return matches;
    }

    // 도서 ID와 등록번호는 목록 변경 검증에만 사용하고, 응답에는 목록 내 일련번호를 담는다.
    private String version(List<Row> rows) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(rows));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<Row> rows(long shelfId, boolean lock) {
        return db.query("""
                select book_id, registration_no, title, call_number_raw, classification_no, book_symbol,
                       copy_number, lifecycle_status, author, publisher, published_year, isbn
                from book where expected_shelf_id=? and lifecycle_status <> 'DISPOSED'
                    and loan_status not in ('ON_LOAN','LOST') order by book_id
                """ + (lock ? " for share" : ""), (rs, index) -> {
            var info = new BookMatchInfo(rs.getLong("book_id"), rs.getString("registration_no"),
                    rs.getString("title"), rs.getString("call_number_raw"), rs.getString("classification_no"),
                    rs.getString("book_symbol"), rs.getString("copy_number"), shelfId,
                    LifecycleStatus.valueOf(rs.getString("lifecycle_status")));
            return new Row(info, new Entry(index + 1, info.title(), rs.getString("author"), rs.getString("publisher"),
                    rs.getObject("published_year", Integer.class), info.callNumberRaw(), info.copyNumber(),
                    rs.getString("isbn")));
        }, shelfId);
    }
}
