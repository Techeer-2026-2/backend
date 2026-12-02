# design — DB·API 설계·트레이드오프

| id | 상태 | 한 줄 요약 |
|---|---|---|
| [2026-10-16-track-mood-scores](db/2026-10-16-track-mood-scores.md) | 제안 | 장르별 곡 저장 대신 곡마다 분위기 8개의 점수(0~1)를 별도 테이블에 저장한다 |
| [2026-10-16-playlist-type-column](db/2026-10-16-playlist-type-column.md) | 제안 | playlists.type 을 추가해 자동 생성 목록을 구분하고 운영 DB 는 수동 ALTER 로 반영한다 |
| [2026-10-16-no-location-ranking-in-generate](api/2026-10-16-no-location-ranking-in-generate.md) | 대체됨 | 주변 랭킹 가산점은 랭킹 곡과 iTunes 곡의 ID 연결이 생긴 뒤 별도 이슈로 한다 |
| [2026-10-16-member-token-with-header-fallback](api/2026-10-16-member-token-with-header-fallback.md) | 제안 | @MemberId 는 로그인 토큰을 우선하고 X-Member-Id 는 설정으로 끌 수 있게 병행하며 내 정보 API 는 닉네임만 수정한다 |
| [2026-10-16-playlist-share-port-from-pr83](api/2026-10-16-playlist-share-port-from-pr83.md) | 제안 | PR #83 의 자체 플레이리스트를 쓰지 않고 develop 의 Playlist·@MemberId 위에 공유 토큰과 청취 기록만 다시 구현한다 |
| [2026-10-16-commute-session-scope](api/2026-10-16-commute-session-scope.md) | 제안 | 통근 세션은 시작·이벤트·종료·취소·요약만 하고 남은 시간은 프론트가 계산하며 정차역·경로 좌표는 이번에 뺀다 |
| [2026-10-16-location-popularity-boost](api/2026-10-16-location-popularity-boost.md) | 제안 | 추천 적합도에 주변 인기곡 가산점(최대 +50%, 차트 범위가 넓을수록 약하게)을 곱하고 분위기 후보 풀 밖의 곡은 넣지 않는다 |
| [2026-10-17-global-top100-port-from-pr103](api/2026-10-17-global-top100-port-from-pr103.md) | 제안 | 옛 랭킹 구현이 딸려 와 충돌하는 PR #103 을 합치지 않고 전체 Top 100·순위 변동만 develop 의 Top 50 기준에 맞춰 다시 적용했다 |
| [2026-10-29-campaign-banner-image-s3](api/2026-10-29-campaign-banner-image-s3.md) | 제안 | 캠페인 등록·수정을 multipart(request JSON + image 파일)로 바꾸고 이미지는 S3 에 저장, 운영 권한은 EC2 IAM 역할로 받는다 |
| [2026-11-09-ranking-track-artwork-duration](api/2026-11-09-ranking-track-artwork-duration.md) | 제안 | 차트 API 의 track 에 artworkUrl·trackTimeMillis 를 내려주기 위해 ranking.track 에 nullable 컬럼 2개를 추가하고 곡 등록 PUT 으로 받는다 |
| [2026-11-12-campaign-spend-and-detail-api](api/2026-11-12-campaign-spend-and-detail-api.md) | 확정 | 노출당 차감은 min(내 입찰가, 다음 경쟁가+1원)로 하고 필드는 #128 이름, 추이는 시간·일, AI 요약은 Claude API, PDF는 OpenPDF를 쓴다 |
| [2026-11-19-banner-match-by-member](db/2026-11-19-banner-match-by-member.md) | 제안 | target_users 를 없애고 users 에 age_group·gender 를 추가해 /banners/match 는 @MemberId 회원으로 매칭하며 노출·클릭의 target_user_id 컬럼에는 회원 ID 를 담는다 |
| [2026-11-22-ad-pipeline-kafka-clickhouse](db/2026-11-22-ad-pipeline-kafka-clickhouse.md) | 제안 | 클릭은 DB 없이 Kafka로 보내고 집계는 ClickHouse MV, 원본은 S3, 확정은 매일 03:00 재계산으로 맞추며 Redis는 추가하지 않는다 |
| [2026-11-22-banner-request-id-and-outbox](db/2026-11-22-banner-request-id-and-outbox.md) | 제안 | 배너 요청마다 X-Request-Id를 받아 유니크 표로 한 번만 차감하고, 노출 발행은 같은 트랜잭션의 outbox 행을 릴레이가 Kafka로 보낸다 |
| [2026-12-02-banner-confirm-before-charge](db/2026-12-02-banner-confirm-before-charge.md) | 제안 | 배너 과금을 요청 때가 아니라 화면 확인 때 하고 확인 API 를 따로 둬서, 본 광고만 차감하고 노출 ID 를 확인 때 검사한다 |
