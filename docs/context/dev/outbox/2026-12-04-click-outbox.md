---
id: 2026-12-04-click-outbox
title: 클릭도 노출과 같이 아웃박스 테이블을 거쳐 카프카로 보낸다
zone: dev
status: 제안
recorder: kmssss56
ai: Claude
recorded: 2026-12-04
discussed: 2026-12-03~2026-12-04
refs: "#232"
files: src/main/java/com/techeer/backend/domain/click/service/ClickService.java, src/main/java/com/techeer/backend/domain/click/service/ClickOutboxService.java, src/main/java/com/techeer/backend/domain/outbox/service/OutboxRelay.java
summary: 클릭을 요청 안에서 아웃박스 행으로 남기고 릴레이가 ad-clicked 로 보내며, 카프카 직접 발행과 실패 보관 경로는 없앤다
---

## 왜
- 기존 클릭은 요청 안에서 카프카에 직접 보냈다. 카프카가 느리면 요청이 기다리고, 실패하면 보관 테이블과 재전송기가 따로 필요했다.
- 노출은 이미 아웃박스(같은 트랜잭션에 행 저장 → 릴레이가 발행)를 쓰므로, 클릭도 같은 방식이면 보관 경로를 따로 둘 필요가 없어진다.

## 결정
- 클릭 요청은 노출 존재 확인 후 아웃박스 행(`event_type = AD_CLICKED`) 1건만 저장한다. 응답은 항상 201.
- 릴레이는 행의 `event_type` 으로 토픽을 고른다 (`AD_CLICKED` → `ad-clicked`, 나머지 → `ad-impressed`).
- 카프카 직접 발행(`ClickService`), 실패 보관(`click_fallback` 기록 코드), 재전송기는 쓰지 않는다. 테이블과 DDL 은 이 PR 에서 지우지 않는다 (후속 정리).

## 대안
| 대안 | 기각 이유 |
|---|---|
| 요청 안에서 카프카 직접 발행 + 보관 (develop 현재) | 카프카 지연이 요청 응답에 그대로 들어가고, 보관 경로가 별도로 필요하다 |
| 클릭을 DB 에만 쓰고 배치로 카프카 전송 | 아웃박스와 같은 역할을 새로 만드는 것이라 중복이 된다 |

## 측정 (로컬 1대, 커넥션 풀 10, 1회)
- 클릭 정상 부하 300묶음/s: 노출·클릭 p95 5.1ms, 실패 0%.
- 같은 조건에서 develop 은 클릭 p95 7.7ms (3회 중앙값, 기존 기록). 요청 안 카프카 전송 대기가 없어졌다.
- 800묶음/s 에서는 노출 예산 행 잠금 때문에 여전히 무너진다 (클릭 아웃박스와 무관).

## 되돌릴 조건
- 아웃박스 행이 DB 용량이나 릴레이 지연으로 감당이 안 될 때 (#233 의 릴레이 개선과 함께 본다).
- 클릭 대기열이 쌓여 ClickHouse 집계가 늦어질 때.
