package com.__found.smart_library.domain.shelf.service;

import com.__found.smart_library.domain.shelf.dto.FloorLayout;
import com.__found.smart_library.domain.shelf.dto.ShelfCreateRequest;
import com.__found.smart_library.domain.shelf.dto.ShelfResponse;
import com.__found.smart_library.global.exception.BusinessException;
import com.__found.smart_library.global.exception.ErrorCode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashSet;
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

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public FloorLayout.Snapshot layout(long id) {
        FloorLayout floor = jdbc.query("SELECT * FROM shelf_floor WHERE id = ?", FloorLayoutService::read, id)
                .stream().findFirst().orElseThrow(() -> new BusinessException(ErrorCode.FLOOR_NOT_FOUND));
        return new FloorLayout.Snapshot(floor, shelves.list(floor.zone(), floor.floorNo(), true));
    }

    @Transactional
    public FloorLayout create(FloorLayout.Create request) {
        return jdbc.query("""
                INSERT INTO shelf_floor(zone, floor_no) VALUES (?, ?)
                ON CONFLICT (zone, floor_no) DO NOTHING RETURNING *
                """, FloorLayoutService::read, request.zone().trim(), request.floorNo())
                .stream().findFirst().orElseThrow(() -> new BusinessException(ErrorCode.FLOOR_DUPLICATED));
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
        String zone = request.zone().trim();
        try {
            jdbc.update("UPDATE shelf_floor SET zone = ?, floor_no = ?, revision = revision + 1 WHERE id = ?",
                    zone, request.floorNo(), id);
        } catch (DuplicateKeyException duplicate) {
            throw new BusinessException(ErrorCode.FLOOR_DUPLICATED);
        }
        jdbc.update("UPDATE shelf SET zone = ?, floor_no = ?, updated_at = CURRENT_TIMESTAMP WHERE zone = ? AND floor_no = ?",
                zone, request.floorNo(), floor.zone(), floor.floorNo());
        return new FloorLayout(id, zone, request.floorNo(), floor.revision() + 1);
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
        var codes = new HashSet<String>();
        for (var change : request.changes()) {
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
        jdbc.update("UPDATE shelf_floor SET revision = revision + 1 WHERE id = ?", id);
        return new FloorLayout(id, floor.zone(), floor.floorNo(), floor.revision() + 1);
    }
}
