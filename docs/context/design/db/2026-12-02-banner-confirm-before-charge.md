---
id: 2026-12-02-banner-confirm-before-charge
title: 배너 과금을 요청 때가 아니라 화면 확인 때 하고, 확인 API 를 따로 둔다
zone: design
status: 제안
recorder: kmssss56
ai: Claude
recorded: 2026-12-02
discussed: 2026-12-02
refs: "#227"
files: src/main/java/com/techeer/backend/domain/banner/service/BannerService.java, docs/sql/ad-pipeline/007_banner_confirm.sql
summary: 배너 매칭은 광고 1개와 노출 ID 만 정하고, 프론트가 화면에 보였다고 확인한 뒤에만 예산을 차감하고 노출을 기록한다
---

## 왜
지금은 `/banners/match` 를 부르는 순간 예산을 깎고 노출을 기록한다. 광고를 받았지만 화면에 안 떴어도 과금되므로
광고주 입장에서 본 광고만 돈을 내야 한다는 노션 제안("광고 노출 제안")과 맞지 않는다.

## 결정
1. 매칭 (`GET /api/v1/banners/match`): 광고 1개를 고르고 `notificationId` 를 발급한다. 예산을 깎지 않고
   `ad_impressions`·`campaign_stats`·아웃박스도 건드리지 않는다. 고른 캠페인과 차감 예정액만 `banner_requests` 에 남긴다.
   남은 예산이 차감액보다 적은 캠페인은 후보에서 뺀다.
2. 확인 (`POST /api/v1/banners/impressions/{notificationId}/confirm`): 요청한 회원이 그 노출의 대상인지 확인하고,
   아직 확인 전인 노출만 `confirmed_at` 을 채운 뒤, 캠페인이 진행 중이고 예산이 남았을 때만 차감한다.
   같은 트랜잭션에서 노출 기록, 노출 수 증가, 아웃박스(Kafka 발행용)를 남긴다. 어느 하나라도 실패하면 전부 되돌린다.
3. 같은 노출을 여러 번 확인해도 한 번만 차감한다. 다른 회원의 노출은 존재를 드러내지 않도록 404 로 응답한다.
4. 확인 때 캠페인이 중지·종료됐거나 예산이 모자라면 409 (`BANNER_NOT_CONFIRMABLE`)로 응답하고 노출을 남기지 않는다.
5. 노출이 실제로 1초 이상 보였는지는 서버가 확인하지 않는다 (수용).
6. 요청 때는 `ad_impressions` 에 "미확인" 행을 만들지 않는다. 확인 때만 노출 행을 만든다.
   `banner_requests` 에 `confirmed_at` 을 두어 별도 확인 표를 만들지 않는다.

## 대안
| 대안 | 기각 이유 |
|---|---|
| 요청 때 노출 행을 만들고 "미확인" 상태 칸을 둔다 | 안 본 광고 행이 쌓이고, 클릭·집계가 모두 상태를 걸러야 한다 |
| 확인 실패를 별도 큐에 저장해 반드시 과금한다 | 발표 규모에서 구현이 크게 늘어난다. 누락을 받아들이는 쪽을 골랐다 |
| 매칭 응답을 바로 확정 노출로 두고 확인만 나중에 한다 | 요청 때 차감을 그대로 두게 되어 문제의 원인이 남는다 |

## 되돌릴 조건
- 팀이 노출 기준(50%·1초)을 바꾸거나, 확인 누락이 과금 누락으로 문제가 될 때
- 프론트가 확인 API 를 호출하지 않는 배포 상태에서는 과금이 0원이 된다. 프론트 연동 전에 백엔드를 배포하지 않는다.
