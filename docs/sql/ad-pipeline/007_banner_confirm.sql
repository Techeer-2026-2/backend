-- 007: 노출 과금을 화면 확인 뒤로 옮긴다 (이슈 #227).
-- 요청(/banners/match) 때 고른 캠페인·차감액을 저장하고, 확인(confirm) 때 차감했는지 confirmed_at 으로 남긴다.
-- 두 번 실행해도 같은 결과. 운영 DB 는 배포 전에 한 번 적용한다 (ddl-auto: validate).
ALTER TABLE banner_requests ADD COLUMN IF NOT EXISTS campaign_id   BIGINT;
ALTER TABLE banner_requests ADD COLUMN IF NOT EXISTS charged_amount BIGINT;
ALTER TABLE banner_requests ADD COLUMN IF NOT EXISTS confirmed_at  TIMESTAMP;

-- 노출 ID 로 요청을 찾으므로, 같은 노출 ID 가 두 요청에 붙지 않게 막는다 (NULL 은 여러 개 허용).
CREATE UNIQUE INDEX IF NOT EXISTS ux_banner_requests_notification_id
    ON banner_requests (notification_id) WHERE notification_id IS NOT NULL;
