package com.techeer.backend.domain.outbox.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.techeer.backend.domain.outbox.EventPublishException;
import com.techeer.backend.domain.outbox.EventPublisher;
import com.techeer.backend.domain.outbox.entity.OutboxEvent;
import com.techeer.backend.domain.outbox.repository.OutboxEventRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 아웃박스 릴레이. PENDING 행을 outbox_id 순서대로 Kafka ad-impressed 에 보내고 PUBLISHED 로 바꾼다.
 * 본문 오류는 FAILED로 격리한다. Kafka 전송 실패는 PENDING을 유지하고 다음 주기에 재시도한다.
 * 토픽마다 따로 조회하므로 한 토픽의 실패가 다른 토픽을 막지 않는다. 같은 토픽 안에서는 순서를 지키려고 건너뛰지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OutboxRelay {

    private final OutboxEventRepository outboxEventRepository;
    private final EventPublisher eventPublisher;
    private final OutboxStatusService outboxStatusService;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${relay.outbox.interval-ms:1000}")
    public void relay() {
        relayTopic(EventPublisher.AD_IMPRESSED, "AD_IMPRESSED");
        relayTopic(EventPublisher.AD_CLICKED, "AD_CLICKED");
    }

    /**
     * 한 토픽의 PENDING 행을 outbox_id 순서로 보낸다. 본문이 잘못된 행은 FAILED 로 격리하고 계속 간다.
     * Kafka 발행이 실패하면 이 토픽만 이번 주기를 멈추고, 그 행은 PENDING 으로 남아 다음 주기에 다시 보낸다.
     */
    private void relayTopic(String topic, String eventType) {
        for (OutboxEvent row : outboxEventRepository
                .findTop500ByStatusAndEventTypeOrderByOutboxIdAsc(OutboxEvent.Status.PENDING, eventType)) {
            String key;
            try {
                JsonNode root = objectMapper.readTree(row.getPayload());
                JsonNode campaignId = root == null ? null : root.get("campaign_id");
                if (campaignId == null || campaignId.isNull()) {
                    fail(row, OutboxEvent.FailureReason.MISSING_CAMPAIGN_ID);
                    continue;
                }
                if (!campaignId.isIntegralNumber() || !campaignId.canConvertToLong() || campaignId.longValue() <= 0) {
                    fail(row, OutboxEvent.FailureReason.INVALID_CAMPAIGN_ID);
                    continue;
                }
                key = campaignId.asText();
            } catch (JsonProcessingException e) {
                fail(row, OutboxEvent.FailureReason.INVALID_JSON);
                continue;
            }
            try {
                eventPublisher.publish(topic, key, row.getPayload());
            } catch (EventPublishException e) {
                log.warn("아웃박스 발행 실패, 이 토픽은 다음 주기에 재시도: topic={}, outbox_id={}", topic, row.getOutboxId(), e);
                return;
            }
            outboxStatusService.markPublished(row.getOutboxId());
        }
    }

    /** 발행 완료 후 하루가 지난 행을 지운다. 매일 새벽 4시 30분 (서울). */
    @Scheduled(cron = "0 30 4 * * *", zone = "Asia/Seoul")
    public void cleanupPublished() {
        int deleted = outboxStatusService.deletePublishedBefore(LocalDateTime.now(clock).minusDays(1));
        if (deleted > 0) {
            log.info("발행 완료 아웃박스 행 정리: {}건", deleted);
        }
    }

    private void fail(OutboxEvent row, OutboxEvent.FailureReason reason) {
        outboxStatusService.markFailed(row.getOutboxId(), reason);
        log.error("아웃박스 본문 오류를 FAILED로 격리: id={}, reason={}", row.getOutboxId(), reason);
    }
}
