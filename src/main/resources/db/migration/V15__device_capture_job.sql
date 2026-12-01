-- Retain the job after session deletion so the worker can release the ECS task.
CREATE TABLE device_capture_job (
    session_id bigint PRIMARY KEY,
    shelf_id bigint NOT NULL,
    shelf_code varchar(50) NOT NULL,
    device_id uuid,
    upload_token uuid NOT NULL DEFAULT gen_random_uuid(),
    phase varchar(12) NOT NULL CHECK (
        phase IN ('QUEUED','WARMING','READY','CLAIMED','SAVED','EXPIRED','CANCELLED')
    ),
    expires_at timestamptz NOT NULL
);

CREATE UNIQUE INDEX device_capture_single_active ON device_capture_job ((1))
    WHERE phase IN ('WARMING','READY','CLAIMED');
CREATE INDEX device_capture_queued ON device_capture_job (session_id) WHERE phase = 'QUEUED';
