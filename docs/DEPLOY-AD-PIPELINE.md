# ⚠️ 배포 전 필수 체크 — 광고 파이프라인 (Kafka · ClickHouse · 아웃박스)

> 이 문서를 읽지 않고 배포하면 앱이 뜨지 않거나 배너가 나가지 않습니다. 배포 담당자는 **위에서부터 순서대로** 확인하세요.

## 🚫 막는 항목 (이것 없이 배포하면 실패)

| # | 확인 | 이유 |
|---|---|---|
| 1 | **ClickHouse 가 먼저 떠 있어야 함** (`CLICKHOUSE_URL` 설정) | `clickhouse.init-schema: true` 기본값. ClickHouse 에 연결 못 하면 **앱이 기동하지 않음** |
| 2 | **Kafka 브로커와 `KAFKA_BOOTSTRAP_SERVERS` 설정** | 기본값이 `localhost:9092` 라서 운영에서는 연결 실패 |
| 3 | **토픽 생성**: `ad-impressed`, `ad-clicked` (파티션 3, 보관 7일 = 604800000) | `docker-compose.yml` 의 `kafka-init` 은 로컬용. 운영 compose 에는 없음 |
| 4 | **운영 DB SQL 먼저 적용** | 새 코드가 `outbox`, `banner_requests`, `click_fallback` 표를 바로 씀. 순서는 `운영_DB_적용_순서.md` |
| 5 | **프론트(#84) 먼저 배포** | `/banners/match` 는 `X-Request-Id` 헤더가 **필수**. 프론트가 안 보내면 400 |

> ✅ 운영 `docker-compose.prod.yml` 에 kafka · kafka-init · clickhouse 와 백엔드 환경변수를 추가했습니다 (PR chore/prod-kafka-clickhouse). **EC2 에 `CLICKHOUSE_PASSWORD` 를 `~/backend/.env` 에 넣어야 합니다.**
> ⚠️ EC2 가 프리티어(1GB)면 메모리가 부족할 수 있습니다. 서버 사양을 먼저 정하세요.

## 📋 배포 순서

1. 운영 DB 확인 (`\d campaigns`, `\d ad_impressions`, `\d click_events`) 및 백업
2. 운영 DB SQL 적용: `001 → 002 → 003 → 005 → 006 → 007` (004 는 이미 있는지 확인). 007은 Outbox 실패 사유·시각 컬럼과 FAILED 상태 CHECK를 반영하므로 새 앱 배포 전에 적용한다. 실패 기록 운영은 [OUTBOX-FAILURES.md](OUTBOX-FAILURES.md), 기존 SQL 순서는 `운영_DB_적용_순서.md` 참고.
3. ClickHouse 기동 + 스키마 확인 (`src/main/resources/clickhouse/001_schema.sql`)
4. Kafka 기동 + 토픽 2개 생성
5. 백엔드 환경변수: `KAFKA_BOOTSTRAP_SERVERS`, `CLICKHOUSE_URL`, `CLICKHOUSE_USER`, `CLICKHOUSE_PASSWORD`, `JWT_SECRET`
6. 프론트 #84 배포
7. 백엔드 배포 후 확인: 배너 요청(`X-Request-Id` 포함) → 200, 같은 ID 재요청 → 같은 결과, 클릭 → 201

## ⚠️ 클릭 보관 행 이관 (click_fallback → outbox) — 재전송기 삭제 전 필수

클릭 재전송기가 없어진 뒤에는 `click_fallback` 에 남은 `PENDING` 행을 보낼 코드가 없습니다. 그래서 아래 순서로 옮깁니다.

1. **기존 백엔드의 클릭 쓰기를 먼저 멈춥니다.** 기존 백엔드가 도는 동안에는 확인과 이관 사이에 새 `PENDING` 행이 생길 수 있습니다. 기존 백엔드를 내리거나 클릭 API를 막은 뒤 다음 단계를 진행하세요.
2. 잔여 행 확인 (0 이면 이관 불필요)
```sql
SELECT count(*) FROM click_fallback WHERE status = 'PENDING';
```
3. 0 이 아니면 운영 DB 백업 후 한 트랜잭션으로 이관
```sql
BEGIN;
INSERT INTO outbox (event_type, notification_id, payload, status, created_at)
SELECT 'AD_CLICKED', notification_id, payload, 'PENDING', created_at
FROM click_fallback WHERE status = 'PENDING';
UPDATE click_fallback SET status = 'SENT', sent_at = now() WHERE status = 'PENDING';
COMMIT;
```
4. 2번 쿼리를 다시 실행해 0 인지 확인한 뒤 새 백엔드를 배포합니다.
5. 배포 후 확인: `SELECT count(*) FROM outbox WHERE event_type = 'AD_CLICKED' AND status = 'PENDING';` 이 줄어드는지 봅니다.

> 지연 안내: 릴레이는 1초 주기로 돌지만, 대기열이 많거나 Kafka가 느리면 이관된 클릭의 전송은 1초보다 늦을 수 있습니다.

## 🔁 되돌리기 (문제가 생기면)

- 백엔드: 직전 이미지로 롤백
  - **롤백 전 확인**: `SELECT count(*) FROM outbox WHERE event_type = 'AD_CLICKED' AND status = 'PENDING';` 이 0 이어야 합니다. 직전 이미지의 릴레이는 이벤트 종류를 보지 않고 모두 `ad-impressed` 로 보내므로, 0 이 아니면 클릭이 노출 토픽으로 잘못 나갑니다. 0 이 아니면 롤백하지 말고 먼저 클릭 행을 처리하세요.
- 운영 DB: 표는 `DROP TABLE` 로 제거 가능. **005(데이터 변경)는 백업에서 복원**
- 프론트: 직전 버전으로 롤백

## 📌 알아둘 것

- DB 사본(`click_events` 에 쓰는 컨슈머)은 제거했습니다. `click_events` 는 요청 경로에서 더 이상 쓰이지 않습니다.
- 클릭 집계의 실시간 값은 ClickHouse 가 만들고, 확정 값은 매일 03:00 재계산이 만듭니다.
