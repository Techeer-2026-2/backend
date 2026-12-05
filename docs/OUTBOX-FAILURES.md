# Outbox 실패 격리와 재처리

## 배포

새 애플리케이션 시작 전에 PostgreSQL에 `docs/sql/ad-pipeline/007_outbox_failure.sql`을 적용한다.
기존 데이터는 유지하며 두 nullable 컬럼을 추가하고 `outbox_status_check`가 FAILED를 허용하도록 확장한다.
기존 CHECK가 없는 SQL 생성 DB와 Hibernate가 만든 CHECK가 있는 DB 모두 적용 가능하며, 반복 적용할 수 있다.
실패 사유는 `INVALID_JSON`, `MISSING_CAMPAIGN_ID`, `INVALID_CAMPAIGN_ID`이다.
서버가 만드는 `campaign_id`는 양의 정수다.

## 확인

깨진 본문은 FAILED로 격리한다. Kafka 전송 장애는 PENDING으로 남겨 다음 주기에 재시도한다.
FAILED는 자동 정리 대상에서 제외되므로 원본을 조사할 수 있다.

```sql
SELECT outbox_id, notification_id, failure_reason, failed_at
FROM outbox WHERE status = 'FAILED' ORDER BY outbox_id;
```

## 수동 재처리

로그에 원본 본문을 출력하지 않는다. DB 접근 권한이 있는 담당자가 개별 행을 조사한다.
재처리 시 대상 ID 하나를 지정해 행을 잠그고 본문을 수정한 뒤 PENDING으로 돌린다.
재처리 전에 아래를 먼저 확인한다.
- 이벤트 종류(`AD_IMPRESSED`, `AD_CLICKED`)별 필수 필드: `notification_id`, `campaign_id`(양의 정수), `event_at`(형식 `yyyy-MM-dd HH:mm:ss`). 그 밖의 필드는 같은 종류의 정상 행과 비교해 확인한다.
- 복구할 값을 확인할 수 없으면 본문을 발행하거나 PENDING으로 바꾸지 않는다. 행은 FAILED로 남기고 사유를 기록한다.
- 원본 보관 소비자(`raw.enabled=true`)가 켜진 환경에서 `event_at`이 없으면 같은 Kafka 배치를 반복 실패하므로, 재처리 본문에는 반드시 `event_at`을 넣는다.

아래 매개변수에는 확인한 실제 값을 바인딩한다. notification_id를 바꾸면 중복 집계될 수 있다.

```sql
BEGIN;
SELECT outbox_id, payload FROM outbox
WHERE outbox_id = :outbox_id AND status = 'FAILED' FOR UPDATE;
UPDATE outbox
SET payload = :corrected_payload, status = 'PENDING',
    failure_reason = NULL, failed_at = NULL
WHERE outbox_id = :outbox_id AND status = 'FAILED';
COMMIT;
```

다음 릴레이 실행 뒤 PUBLISHED 여부를 확인한다.
FAILED가 다시 생기면 생산 경로의 본문 생성 문제를 먼저 수정한다.
코드 롤백 시 추가 컬럼과 FAILED 행을 유지한다. 컬럼 삭제는 후속 배포에 필요한 정보를 잃을 수 있다.
