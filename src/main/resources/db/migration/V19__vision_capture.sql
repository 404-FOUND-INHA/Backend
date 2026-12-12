-- 한 번의 촬영으로 서가 한 곳의 점검을 완료한 경우에만 생성한다.
CREATE TABLE vision_capture (
    scan_session_id BIGINT PRIMARY KEY,
    shelf_id BIGINT NOT NULL,
    image_sha256 CHAR(64) NOT NULL,
    original_path VARCHAR(255) NOT NULL,
    annotated_path VARCHAR(255) NOT NULL,
    image_width INT NOT NULL,
    image_height INT NOT NULL,
    spines JSONB NOT NULL CHECK (jsonb_typeof(spines) = 'array' AND jsonb_array_length(spines) > 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    FOREIGN KEY (scan_session_id, shelf_id)
        REFERENCES scan_session_shelf (scan_session_id, shelf_id) ON DELETE CASCADE
);
