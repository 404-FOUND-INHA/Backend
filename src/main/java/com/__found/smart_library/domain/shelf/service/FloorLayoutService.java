package com.__found.smart_library.domain.shelf.service;

import com.__found.smart_library.domain.shelf.dto.FloorLayout;
import com.__found.smart_library.domain.shelf.dto.ShelfCreateRequest;
import com.__found.smart_library.domain.shelf.dto.ShelfResponse;
import com.__found.smart_library.global.exception.BusinessException;
import com.__found.smart_library.global.exception.ErrorCode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class FloorLayoutService {
    private final JdbcTemplate jdbc;
    private final ShelfService shelves;

    private static FloorLayout read(ResultSet row, int index) throws SQLException {
        return new FloorLayout(row.getLong("id"), row.getString("zone"), row.getInt("floor_no"), row.getLong("revision"));
    }

    public List<FloorLayout> list() {
        return jdbc.query("SELECT * FROM shelf_floor ORDER BY zone, floor_no", FloorLayoutService::read);
    }

    /** 등록된 빈 자료실과 층 미지정 서가도 포함한다. 점검 이력은 해당 자료실의 대상 서가를 기준으로 한다. */
    public List<FloorLayout.Room> rooms() {
        record RoomKey(String zone, Integer floorNo) {}
        return jdbc.query("""
                WITH rooms AS (
                    SELECT zone, floor_no FROM shelf_floor
                    UNION
                    SELECT zone, floor_no FROM shelf WHERE zone IS NOT NULL AND trim(zone) <> ''
                ), latest AS (
                    SELECT DISTINCT ON (s.shelf_id) s.zone, s.floor_no, s.shelf_id, r.scan_session_id,
                           COALESCE(r.finalized_at, r.started_at, r.created_at) AS inspected_at
                    FROM shelf s
                    JOIN scan_session_shelf t ON t.shelf_id = s.shelf_id
                    JOIN scan_session r ON r.scan_session_id = t.scan_session_id
                    WHERE t.scan_status = 'RESULT_RECEIVED' AND r.target_area = s.zone
                    ORDER BY s.shelf_id, inspected_at DESC, r.scan_session_id DESC
                )
                SELECT f.id, rooms.zone, rooms.floor_no, latest.shelf_id, latest.scan_session_id
                FROM rooms
                LEFT JOIN shelf_floor f USING (zone, floor_no)
                LEFT JOIN latest ON latest.zone = rooms.zone AND latest.floor_no IS NOT DISTINCT FROM rooms.floor_no
                ORDER BY latest.inspected_at DESC NULLS LAST, latest.scan_session_id DESC NULLS LAST,
                         rooms.zone, rooms.floor_no, latest.shelf_id
                """, rows -> {
            var rooms = new LinkedHashMap<RoomKey, FloorLayout.Room>();
            while (rows.next()) {
                var key = new RoomKey(rows.getString("zone"), rows.getObject("floor_no", Integer.class));
                Long sessionId = rows.getObject("scan_session_id", Long.class);
                Long floorId = rows.getObject("id", Long.class);
                var room = rooms.computeIfAbsent(key, k -> new FloorLayout.Room(
                        floorId, k.zone(), k.floorNo(), sessionId, new HashMap<>()));
                if (sessionId != null) room.shelfSessions().put(rows.getLong("shelf_id"), sessionId);
            }
            return List.copyOf(rooms.values());
        });
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public FloorLayout.Snapshot layout(long id) {
        FloorLayout floor = jdbc.query("SELECT * FROM shelf_floor WHERE id = ?", FloorLayoutService::read, id)
                .stream().findFirst().orElseThrow(() -> new BusinessException(ErrorCode.FLOOR_NOT_FOUND));
        return new FloorLayout.Snapshot(floor, shelves.list(floor.zone(), floor.floorNo(), true));
    }

    @Transactional
    public FloorLayout create(FloorLayout.Create request) {
        FloorLayout floor = jdbc.query("""
                INSERT INTO shelf_floor(zone, floor_no) VALUES (?, ?)
                ON CONFLICT (zone, floor_no) DO NOTHING RETURNING *
                """, FloorLayoutService::read, request.zone().trim(), request.floorNo())
                .stream().findFirst().orElseThrow(() -> new BusinessException(ErrorCode.FLOOR_DUPLICATED));
        if (request.changes() != null && !request.changes().isEmpty()) {
            if (request.changes().stream().anyMatch(change -> change.id() != null)) {
                throw new BusinessException(ErrorCode.INVALID_INPUT);
            }
            return applyChanges(floor, request.changes());
        }
        return floor;
    }

    private FloorLayout lock(long id, long revision) {
        FloorLayout floor = jdbc.query("SELECT * FROM shelf_floor WHERE id = ? FOR UPDATE",
                FloorLayoutService::read, id).stream().findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.FLOOR_NOT_FOUND));
        if (floor.revision() != revision) throw new BusinessException(ErrorCode.CONCURRENT_UPDATE);

        return floor;
    }

    @Transactional
    public FloorLayout update(long id, FloorLayout.Update request) {
        FloorLayout floor = lock(id, request.revision());
        return applyChanges(moveRoom(floor, request.zone().trim(), request.floorNo()), List.of());
    }

    private FloorLayout moveRoom(FloorLayout floor, String zone, int floorNo) {
        if (zone.equals(floor.zone()) && floorNo == floor.floorNo()) return floor;
        try {
            jdbc.update("UPDATE shelf_floor SET zone = ?, floor_no = ? WHERE id = ?",
                    zone, floorNo, floor.id());
        } catch (DuplicateKeyException duplicate) {
            throw new BusinessException(ErrorCode.FLOOR_DUPLICATED);
        }
        jdbc.update("UPDATE shelf SET zone = ?, floor_no = ?, updated_at = CURRENT_TIMESTAMP WHERE zone = ? AND floor_no = ?",
                zone, floorNo, floor.zone(), floor.floorNo());
        return new FloorLayout(floor.id(), zone, floorNo, floor.revision());
    }

    @Transactional
    public void delete(long id, long revision) {
        FloorLayout floor = lock(id, revision);
        jdbc.update("""
                UPDATE shelf SET zone = NULL, floor_no = NULL, map_x = NULL, map_y = NULL, map_z = NULL,
                    updated_at = CURRENT_TIMESTAMP WHERE zone = ? AND floor_no = ?
                """, floor.zone(), floor.floorNo());
        jdbc.update("DELETE FROM shelf_floor WHERE id = ?", id);
    }

    @Transactional
    public FloorLayout save(long id, FloorLayout.Save request) {
        FloorLayout floor = lock(id, request.revision());
        if (request.zone() != null || request.floorNo() != null) {
            if (request.zone() == null || request.zone().isBlank() || request.floorNo() == null) {
                throw new BusinessException(ErrorCode.INVALID_INPUT);
            }
            floor = moveRoom(floor, request.zone().trim(), request.floorNo());
        } else if (request.changes().isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        return applyChanges(floor, request.changes());
    }

    private FloorLayout applyChanges(FloorLayout floor, List<FloorLayout.Change> changes) {
        var codes = new HashSet<String>();
        for (var change : changes) {
            var placement = change.placement();
            String code = change.shelfCode().trim();
            if (!floor.zone().equals(placement.zone()) || !placement.floorNo().equals(floor.floorNo())
                    || !codes.add(code)) throw new BusinessException(ErrorCode.INVALID_INPUT);
            if (change.id() == null) {
                shelves.create(new ShelfCreateRequest(code, placement));
            } else {
                ShelfResponse shelf = shelves.get(change.id());
                if (!code.equals(shelf.shelfCode()) || !floor.zone().equals(shelf.zone())
                        || !placement.floorNo().equals(shelf.floorNo())) throw new BusinessException(ErrorCode.CONCURRENT_UPDATE);
                shelves.place(change.id(), placement);
            }
        }
        jdbc.update("UPDATE shelf_floor SET revision = revision + 1 WHERE id = ?", floor.id());
        return new FloorLayout(floor.id(), floor.zone(), floor.floorNo(), floor.revision() + 1);
    }
}
