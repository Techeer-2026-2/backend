-- 애플리케이션 배포 전에 적용한다. 기존 PENDING/PUBLISHED 행은 그대로 둔다.
ALTER TABLE outbox ADD COLUMN IF NOT EXISTS failure_reason VARCHAR(64);
ALTER TABLE outbox ADD COLUMN IF NOT EXISTS failed_at TIMESTAMP;

-- Hibernate가 만든 기존 CHECK도 FAILED를 허용하도록 확장한다.
ALTER TABLE outbox DROP CONSTRAINT IF EXISTS outbox_status_check;
ALTER TABLE outbox ADD CONSTRAINT outbox_status_check
    CHECK (status IN ('PENDING', 'PUBLISHED', 'FAILED'));
