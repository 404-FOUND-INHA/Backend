package com.__found.smart_library.domain.device;

import com.__found.smart_library.domain.scan.repository.ScanSessionShelfRepository;
import com.__found.smart_library.domain.scan.service.ScanSessionService.Created;
import com.__found.smart_library.global.exception.BusinessException;
import com.__found.smart_library.global.exception.ErrorCode;
import com.__found.smart_library.global.lock.PostgresAdvisoryLock;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
@ConditionalOnProperty(name = "device.capture.enabled", havingValue = "true")
class CaptureJobs {
    private final JdbcTemplate db;
    private final ScanSessionShelfRepository shelves;
    private final PostgresAdvisoryLock locks;
    private final CaptureRuntime.Fleet fleet;

    private final String shelfCode;

    CaptureJobs(JdbcTemplate db, ScanSessionShelfRepository shelves, PostgresAdvisoryLock locks,
                CaptureRuntime.Fleet fleet, @Value("${device.capture.shelf-code:}") String shelfCode) {
        if (shelfCode.isBlank()) throw new IllegalArgumentException("DEVICE_CAPTURE_SHELF_CODE is required");
        this.db = db;
        this.shelves = shelves;
        this.locks = locks;
        this.fleet = fleet;
        this.shelfCode = shelfCode.trim();
    }

    private static final String ACTIVE = "phase in ('WARMING','READY','CLAIMED')";
    private static final int CAPTURE_LOCK_NAMESPACE = 40420;

    record Job(long sessionId, String shelfCode, UUID uploadToken) {}

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void onSessionCreated(Created event) {
        var targets = shelves.findShelvesByScanSessionId(event.sessionId());
        var selected = targets.stream().filter(s -> s.getShelfCode().equals(shelfCode)).findFirst();
        if (selected.isEmpty()) return;
        var target = selected.get();
        db.update("""
                insert into device_capture_job(session_id, shelf_id, shelf_code, phase, expires_at)
                values (?, ?, ?, 'QUEUED', now() + interval '15 minutes')
                """, event.sessionId(), target.getId(), target.getShelfCode());
    }

    public String phase(long id) {
        return db
                .queryForList(
                        "select phase from device_capture_job where session_id=?", String.class, id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
    }

    private List<Long> active() {
        return db.queryForList(
                "select session_id from device_capture_job where " + ACTIVE + " for update",
                Long.class);
    }

    @Transactional
    public Job claim(UUID device) {
        locks.lock(CAPTURE_LOCK_NAMESPACE, "capture");
        return db
                .query(
                        """
                        update device_capture_job j set phase='CLAIMED',device_id=?
                        where (phase='READY' or (phase='CLAIMED' and device_id=?))
                          and expires_at>now() and exists (select 1 from scan_session_shelf ss
                            where ss.scan_session_id=j.session_id and ss.shelf_id=j.shelf_id
                              and ss.scan_status='WAITING')
                        returning session_id,shelf_code,upload_token
                        """,
                        (rs, n) ->
                                new Job(
                                        rs.getLong(1),
                                        rs.getString(2),
                                        rs.getObject(3, UUID.class)),
                        device,
                        device)
                .stream()
                .findFirst()
                .orElse(null);
    }

    @Scheduled(
            fixedDelayString = "${device.capture.interval-ms:5000}",
            initialDelayString = "${device.capture.interval-ms:5000}")
    @Transactional
    public void reconcile() {
        // Serialize scale-down with a new start, including across Spring replicas.
        locks.lock(CAPTURE_LOCK_NAMESPACE, "capture");
        var ids = active();
        if (ids.isEmpty()) {
            ids = db.queryForList("""
                    update device_capture_job set phase='WARMING'
                    where session_id=(select session_id from device_capture_job where phase='QUEUED'
                                      order by session_id limit 1)
                    returning session_id
                    """, Long.class);
            if (ids.isEmpty()) return;
        }
        long id = ids.get(0);
        String outcome =
                db.queryForObject(
                        """
select case when ss.scan_status='RESULT_RECEIVED' then 'SAVED'
    when ss.shelf_id is null then 'CANCELLED'
    when j.expires_at <= now() then 'EXPIRED' else 'ACTIVE' end
from device_capture_job j left join scan_session_shelf ss
    on ss.scan_session_id=j.session_id and ss.shelf_id=j.shelf_id
where j.session_id=?
""",
                        String.class,
                        id);
        if (!"ACTIVE".equals(outcome)) {
            if (fleet.target(0))
                db.update("update device_capture_job set phase=? where session_id=?", outcome, id);
            return;
        }
        boolean ready = fleet.target(1) && fleet.ready();
        db.update(
                "update device_capture_job set phase=? where session_id=? and phase in"
                    + " ('WARMING','READY')",
                ready ? "READY" : "WARMING",
                id);
    }
}
