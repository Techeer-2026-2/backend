# dev — 구현 방식·알고리즘·버그·실험

| id | 상태 | 한 줄 요약 |
|---|---|---|
| [2026-12-03-outbox-failed-quarantine](outbox/2026-12-03-outbox-failed-quarantine.md) | 제안 | 본문 오류를 FAILED로 바꿔 정상 발행을 막지 않도록 하고 Kafka 장애는 PENDING으로 재시도한다 |
| [2026-10-16-mood-score-signals](music/2026-10-16-mood-score-signals.md) | 제안 | 곡 분위기는 검색어 0.4 + 수치 데이터셋 0.4 + 모델 0.2 가중평균으로 정한다 |
| [2026-10-16-itunes-javascript-content-type](music/2026-10-16-itunes-javascript-content-type.md) | 제안 | /music/search 502 원인은 iTunes 의 text/javascript 응답이고 JSON 컨버터를 추가해 고쳤다 |
| [2026-10-16-weighted-random-with-limits](recommendation/2026-10-16-weighted-random-with-limits.md) | 제안 | 규칙표 가중치 + 가중 무작위 추출, 같은 가수 2곡·같은 장르 30%까지만 |
| [2026-10-16-running-time-fit-in-generate](recommendation/2026-10-16-running-time-fit-in-generate.md) | 제안 | size 가 없고 경로 소요시간을 알면 어림 곡 수+5곡을 가중 무작위로 뽑은 뒤 그 순서대로 소요시간을 넘지 않게(또는 덜 넘치게) 담는다 |
| [2026-11-23-loadtest-skeleton](loadtest/2026-11-23-loadtest-skeleton.md) | 제안 | 부하 테스트는 같은 PostgreSQL 안의 별도 DB 에 고정 시드를 넣고 local,loadtest 프로필로 측정한다 |
| [2026-11-26-ad-archive-offsets](recompute/2026-11-26-ad-archive-offsets.md) | 제안 | Kafka poll 스레드가 배치 저장과 오프셋 커밋을 순서대로 실행한다 |
| [2026-12-04-relay-batch](outbox/2026-12-04-relay-batch.md) | 제안 | 아웃박스 릴레이는 대기 행 조회 인덱스와 500건 묶음 전송으로 따라잡는다 |
| [2026-12-04-click-outbox](outbox/2026-12-04-click-outbox.md) | 제안 | 클릭을 요청 안에서 아웃박스 행으로 남기고 릴레이가 ad-clicked 로 보내며, 카프카 직접 발행과 실패 보관 경로를 없앤다 |
