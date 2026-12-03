-- 애플리케이션 배포 전에 적용한다. 기존 PENDING/PUBLISHED 행은 그대로 둔다.
ALTER TABLE outbox ADD COLUMN IF NOT EXISTS failure_reason VARCHAR(64);
ALTER TABLE outbox ADD COLUMN IF NOT EXISTS failed_at TIMESTAMP;
