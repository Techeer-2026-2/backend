-- 아웃박스 릴레이 대기 행 조회용 인덱스 (#233).
-- 릴레이는 status = 'PENDING' 인 행을 outbox_id 순으로 읽는다. 이 인덱스가 없으면
-- 발행 완료 행을 앞에서부터 훑어 조회가 1초 넘게 걸린다 (실측).
-- 반복 적용해도 안전하다 (IF NOT EXISTS). 기존 행은 바뀌지 않는다.
-- 적용 순서: 이 SQL 을 먼저 적용하고 새 앱을 배포한다. 인덱스 없이 앱만 바뀌어도 동작은 같다 (느리기만 함).
CREATE INDEX IF NOT EXISTS outbox_status_id_idx ON outbox (status, outbox_id);
