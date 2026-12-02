-- 1~4층(구역 A·B·C·D)의 서가를 층마다 12개로 줄이고, 한 화면에 꽉 차게 두 줄(6개씩)로 다시 배치한다.
-- V14 는 이미 적용된 곳의 체크섬 검증이 깨지지 않도록 고치지 않고 이 마이그레이션으로 덮어쓴다.
--
--  * 남기는 서가: 번호 1·2·3·8·11·15·19·22·26·29·31·35 (번호순으로 왼쪽 6개, 오른쪽 6개)
--  * 좌표: (map_x, map_y) 는 서가 중심(cm). 왼쪽 줄 x=270, 오른쪽 줄 x=1170, y=150부터 340cm 간격
--  * 크기: 너비 360cm, 깊이 200cm, 회전 0도
--  * 나머지 서가는 삭제한다. 단, 도서·점검·소재불명·오배치·작업이 연결된 서가는 지우지 않는다.
--  * 몇 번 실행해도 결과가 같다.

DELETE FROM shelf s
WHERE (s.zone, s.floor_no) IN (('A', 1), ('B', 2), ('C', 3), ('D', 4))
  AND s.shelf_no IS NOT NULL
  AND s.shelf_no NOT IN (1, 2, 3, 8, 11, 15, 19, 22, 26, 29, 31, 35)
  AND NOT EXISTS (SELECT 1 FROM book b
                  WHERE b.current_shelf_id = s.shelf_id OR b.expected_shelf_id = s.shelf_id)
  AND NOT EXISTS (SELECT 1 FROM scan_session_shelf x WHERE x.shelf_id = s.shelf_id)
  AND NOT EXISTS (SELECT 1 FROM book_observation x WHERE x.detected_shelf_id = s.shelf_id)
  AND NOT EXISTS (SELECT 1 FROM missing_candidate x WHERE x.expected_shelf_id = s.shelf_id)
  AND NOT EXISTS (SELECT 1 FROM work_task x WHERE x.shelf_id = s.shelf_id)
  AND NOT EXISTS (SELECT 1 FROM misplacement_decision x
                  WHERE x.moved_to_shelf_id = s.shelf_id OR x.moved_from_shelf_id = s.shelf_id
                     OR x.expected_shelf_id = s.shelf_id OR x.detected_shelf_id = s.shelf_id);

UPDATE shelf s
SET map_x = CASE WHEN k.pos < 6 THEN 270 ELSE 1170 END,
    map_y = 150 + (k.pos % 6) * 340,
    width_cm = 360,
    depth_cm = 200,
    rotation_degree = 0,
    updated_at = now()
FROM (VALUES (1, 0), (2, 1), (3, 2), (8, 3), (11, 4), (15, 5),
             (19, 6), (22, 7), (26, 8), (29, 9), (31, 10), (35, 11)) AS k(shelf_no, pos)
WHERE (s.zone, s.floor_no) IN (('A', 1), ('B', 2), ('C', 3), ('D', 4))
  AND s.shelf_no = k.shelf_no;

-- 층 편집 화면이 새 배치를 다시 불러오도록 개정 번호를 올린다.
UPDATE shelf_floor SET revision = revision + 1
WHERE (zone, floor_no) IN (('A', 1), ('B', 2), ('C', 3), ('D', 4));
