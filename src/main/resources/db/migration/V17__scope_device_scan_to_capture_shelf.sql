-- Existing single-camera jobs could leave a room waiting after the assigned shelf was saved.
-- Keep every received result. Remove only the other, unscanned targets of an open device job.
DELETE FROM scan_session_shelf other
USING device_capture_job job, scan_session session, scan_session_shelf assigned
WHERE session.scan_session_id = job.session_id AND session.status = 'IN_PROGRESS'
  AND assigned.scan_session_id = job.session_id AND assigned.shelf_id = job.shelf_id
  AND other.scan_session_id = job.session_id AND other.shelf_id <> job.shelf_id
  AND other.scan_status = 'WAITING';

UPDATE scan_session session
SET status = 'REVIEW', updated_at = CURRENT_TIMESTAMP
FROM device_capture_job job, scan_session_shelf assigned
WHERE session.scan_session_id = job.session_id AND session.status = 'IN_PROGRESS'
  AND assigned.scan_session_id = job.session_id AND assigned.shelf_id = job.shelf_id
  AND assigned.scan_status = 'RESULT_RECEIVED';
