-- 오배치 조치를 회차 확정 전(REVIEW) 1차 조치로 옮긴다. 조치는 기록만 하고 도서 위치는 회차 확정 때 반영한다.
-- 사서 검토가 바뀌거나 취소되면 그 관측의 조치를 무효로 표시한다(기록은 보존, 다시 저장하면 새 조치로 유효해진다).
ALTER TABLE misplacement_decision ADD COLUMN invalidated_at TIMESTAMP NULL;
ALTER TABLE misplacement_decision ADD COLUMN invalidated_reason VARCHAR(30) NULL;
ALTER TABLE misplacement_decision ADD CONSTRAINT ck_misplacement_invalidated_reason
  CHECK (invalidated_reason IN ('REVIEW_CHANGED', 'REVIEW_CANCELED'));
ALTER TABLE misplacement_decision ADD CONSTRAINT ck_misplacement_invalidated_pair
  CHECK ((invalidated_at IS NULL) = (invalidated_reason IS NULL));

COMMENT ON COLUMN misplacement_decision.book_id IS '조치할 때의 대상 도서(자동 매칭 또는 사서가 확정한 도서). 검토로 도서가 바뀌면 다시 저장할 때 바뀐다';
COMMENT ON COLUMN misplacement_decision.invalidated_at IS '사서 검토 변경·취소로 조치가 무효가 된 시각. NULL 이면 무효 표시 없음';
COMMENT ON COLUMN misplacement_decision.invalidated_reason IS 'REVIEW_CHANGED(검토 결과 변경) / REVIEW_CANCELED(검토 취소)';
COMMENT ON COLUMN misplacement_decision.moved_from_shelf_id IS '(이전 방식) 확정 후 조치로 도서를 옮겼을 때 바꾸기 전 서가. 확정 전 조치에서는 쓰지 않는다';
COMMENT ON COLUMN misplacement_decision.moved_to_shelf_id IS '(이전 방식) 확정 후 조치로 도서를 옮긴 서가. 확정 전 조치에서는 쓰지 않는다';
COMMENT ON COLUMN misplacement_decision.moved_book_version IS '(이전 방식) 옮긴 직후 도서 version. 확정 전 조치에서는 쓰지 않는다';
