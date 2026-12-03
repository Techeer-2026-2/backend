---
id: 2026-12-03-outbox-failed-quarantine
title: 깨진 아웃박스 본문은 FAILED로 격리한다
zone: dev
status: 제안
recorder: coder072
ai: Codex
recorded: 2026-12-03
discussed: 2026-12-03
refs: "#230"
summary: 본문 오류를 FAILED로 바꿔 정상 발행을 막지 않도록 하고 Kafka 장애는 PENDING으로 재시도한다
---

## 왜
- 깨진 PENDING 행이 500건을 채우면 고정된 첫 페이지에 갇혀 이후 정상 기록을 발행하지 못한다.

## 결정
- JSON 해석 실패와 campaign_id 누락·형식 오류는 FAILED, 실패 사유 코드, 실패 시각으로 남긴다.
- 배포 SQL은 nullable 컬럼 추가와 기존 상태 CHECK 확장을 함께 처리한다.
- 상태 변경은 PENDING 조건을 둔 UPDATE로 처리해 동시 호출이 기존 상태를 덮어쓰지 않도록 한다.
- Kafka 장애는 PENDING을 유지하며 FAILED는 자동 삭제하거나 자동 재전송하지 않는다.
- 별도 실패 테이블은 데이터 이동·재처리 절차의 범위가 커 이번 변경 이후 별도 검토한다.

## 대안
- 별도 실패 테이블로 분리하는 2번 방안은 저장·이동·재처리 설계를 추가로 정해야 한다.

## 되돌릴 조건
- 실패 데이터가 많아 보관·재처리 운영이 어려워지면 별도 실패 저장소를 검토한다.
