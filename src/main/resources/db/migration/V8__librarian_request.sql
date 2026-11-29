-- 회원가입 시 담당 자료실과 사서 권한 신청을 저장한다.
-- 사서 권한은 가입 즉시 주지 않고, 기존 사서가 승인하면 role 을 LIBRARIAN 으로 바꾼다.
ALTER TABLE app_user
    ADD COLUMN assigned_zone            VARCHAR(30) NULL,
    ADD COLUMN librarian_request_status VARCHAR(20) NULL,
    ADD COLUMN librarian_requested_at   TIMESTAMP   NULL,
    ADD COLUMN librarian_reviewed_at    TIMESTAMP   NULL,
    ADD COLUMN librarian_reviewed_by    BIGINT      NULL;

ALTER TABLE app_user
    ADD CONSTRAINT ck_app_user_librarian_request_status
        CHECK (librarian_request_status IS NULL OR librarian_request_status IN ('PENDING', 'APPROVED', 'REJECTED')),
    ADD CONSTRAINT fk_app_user_librarian_reviewed_by
        FOREIGN KEY (librarian_reviewed_by) REFERENCES app_user (user_id);

-- 승인 대기 목록 조회용. 대기 건만 색인한다.
CREATE INDEX idx_app_user_librarian_pending ON app_user (librarian_requested_at)
    WHERE librarian_request_status = 'PENDING';

COMMENT ON COLUMN app_user.assigned_zone IS '담당 자료실(shelf.zone). 선택 사항';
COMMENT ON COLUMN app_user.librarian_request_status IS '사서 권한 신청 상태: PENDING / APPROVED / REJECTED. 신청하지 않았으면 NULL';
COMMENT ON COLUMN app_user.librarian_requested_at IS '사서 권한 신청 시각';
COMMENT ON COLUMN app_user.librarian_reviewed_at IS '사서 권한 신청 승인·반려 시각';
COMMENT ON COLUMN app_user.librarian_reviewed_by IS '사서 권한 신청을 승인·반려한 사서';
