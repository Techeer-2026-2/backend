package com.techeer.backend.domain.outbox.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.techeer.backend.domain.outbox.EventPublisher;
import com.techeer.backend.domain.outbox.entity.OutboxEvent;
import com.techeer.backend.domain.outbox.repository.OutboxEventRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.support.SendResult;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 아웃박스 릴레이. PENDING 행을 outbox_id 순서대로 500건씩 묶어 카프카에 보낸다.
 * 행의 event_type 으로 토픽을 고른다 (AD_CLICKED → ad-clicked, 그 밖 → ad-impressed).
 * 본문 오류는 FAILED로 격리한다. 묶음 안에서 전송이 실패하면 그 앞까지 성공한 행만 발행 완료로 바꾸고,
 * 나머지는 PENDING 으로 남겨 다음 주기에 다시 보낸다 (순서 유지).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OutboxRelay {

    private static final int BATCH_SIZE = 500;
    private static final int MAX_BATCHES_PER_RUN = 10;
    private static final long SEND_WAIT_SECONDS = 5;

    private final OutboxEventRepository outboxEventRepository;
    private final EventPublisher eventPublisher;
    private final OutboxStatusService outboxStatusService;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${relay.outbox.interval-ms:1000}")
    public void relay() {
        for (int i = 0; i < MAX_BATCHES_PER_RUN; i++) {
            List<OutboxEvent> rows = outboxEventRepository.findPendingBatch(BATCH_SIZE);
            if (rows.isEmpty() || !publishBatch(rows)) {
                return;
            }
        }
    }

    /**
     * 묶음 하나를 보낸다. 모든 전송이 확인되면 true. 중간에 실패하면 앞까지 성공한 행만 발행 완료로 바꾸고 false.
     */
    private boolean publishBatch(List<OutboxEvent> rows) {
        List<Long> ids = new ArrayList<>();
        List<CompletableFuture<SendResult<String, String>>> sends = new ArrayList<>();
        for (OutboxEvent row : rows) {
            String key = campaignKeyOrFail(row);
            if (key == null) {
                continue;
            }
            ids.add(row.getOutboxId());
            sends.add(eventPublisher.sendAsync(topicOf(row), key, row.getPayload()));
        }

        List<Long> sentIds = new ArrayList<>();
        for (int i = 0; i < sends.size(); i++) {
            try {
                sends.get(i).get(SEND_WAIT_SECONDS, TimeUnit.SECONDS);
                sentIds.add(ids.get(i));
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                log.warn("아웃박스 묶음 발행 실패, 앞의 {}건만 발행 완료 처리하고 다음 주기에 재시도: outbox_id={}",
                        sentIds.size(), ids.get(i), e);
                outboxStatusService.markPublishedAll(sentIds);
                return false;
            }
        }
        outboxStatusService.markPublishedAll(sentIds);
        return true;
    }

    /** 발행 완료 후 하루가 지난 행을 지운다. 매일 새벽 4시 30분 (서울). */
    @Scheduled(cron = "0 30 4 * * *", zone = "Asia/Seoul")
    public void cleanupPublished() {
        int deleted = outboxStatusService.deletePublishedBefore(LocalDateTime.now(clock).minusDays(1));
        if (deleted > 0) {
            log.info("발행 완료 아웃박스 행 정리: {}건", deleted);
        }
    }

    private static String topicOf(OutboxEvent row) {
        return "AD_CLICKED".equals(row.getEventType()) ? EventPublisher.AD_CLICKED : EventPublisher.AD_IMPRESSED;
    }

    /** 키(campaign_id)를 읽는다. 본문이 잘못됐으면 FAILED 로 격리하고 null 을 돌려준다. */
    private String campaignKeyOrFail(OutboxEvent row) {
        try {
            JsonNode root = objectMapper.readTree(row.getPayload());
            JsonNode campaignId = root == null ? null : root.get("campaign_id");
            if (campaignId == null || campaignId.isNull()) {
                fail(row, OutboxEvent.FailureReason.MISSING_CAMPAIGN_ID);
                return null;
            }
            if (!campaignId.isIntegralNumber() || !campaignId.canConvertToLong() || campaignId.longValue() <= 0) {
                fail(row, OutboxEvent.FailureReason.INVALID_CAMPAIGN_ID);
                return null;
            }
            return campaignId.asText();
        } catch (JsonProcessingException e) {
            fail(row, OutboxEvent.FailureReason.INVALID_JSON);
            return null;
        }
    }

    private void fail(OutboxEvent row, OutboxEvent.FailureReason reason) {
        outboxStatusService.markFailed(row.getOutboxId(), reason);
        log.error("아웃박스 본문 오류를 FAILED로 격리: id={}, reason={}", row.getOutboxId(), reason);
    }
}
