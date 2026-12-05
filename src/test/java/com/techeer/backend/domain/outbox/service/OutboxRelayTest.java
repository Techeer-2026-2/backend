package com.techeer.backend.domain.outbox.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.techeer.backend.domain.outbox.EventPublisher;
import com.techeer.backend.domain.outbox.entity.OutboxEvent;
import com.techeer.backend.domain.outbox.repository.OutboxEventRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.kafka.support.SendResult;
import org.springframework.test.util.ReflectionTestUtils;

/** 릴레이의 묶음 전송, 실패 시 멈춤, 본문 격리를 확인한다 (Kafka 와 DB 는 목으로 대체). */
class OutboxRelayTest {

    private final OutboxEventRepository repository = mock(OutboxEventRepository.class);
    private final EventPublisher publisher = mock(EventPublisher.class);
    private final OutboxStatusService status = mock(OutboxStatusService.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-26T03:00:00Z"), ZoneId.of("Asia/Seoul"));
    private final OutboxRelay relay = new OutboxRelay(repository, publisher, status, new ObjectMapper(), clock);

    private static OutboxEvent row(long id, long campaignId) {
        return row(id, "AD_IMPRESSED", "{\"notification_id\":\"n-" + id + "\",\"campaign_id\":" + campaignId + "}");
    }

    private static OutboxEvent row(long id, String eventType, String payload) {
        OutboxEvent event = OutboxEvent.create(eventType, "n-" + id, payload, LocalDateTime.now());
        ReflectionTestUtils.setField(event, "outboxId", id);
        return event;
    }

    private static CompletableFuture<SendResult<String, String>> sent() {
        return CompletableFuture.completedFuture(null);
    }

    @Test
    void 대기_행을_묶어_보내고_성공한_행을_한번에_발행_완료로_표시한다() {
        when(repository.findPendingBatchByEventType("AD_IMPRESSED", 500)).thenReturn(List.of(row(1, 12), row(2, 12)), List.of());
        when(publisher.sendAsync(eq("ad-impressed"), eq("12"), anyString())).thenReturn(sent());

        relay.relay();

        verify(publisher, times(2)).sendAsync(eq("ad-impressed"), eq("12"), anyString());
        verify(status).markPublishedAll(List.of(1L, 2L));
    }

    @Test
    void 클릭_행은_ad_clicked_토픽으로_보낸다() {
        when(repository.findPendingBatchByEventType("AD_CLICKED", 500)).thenReturn(List.of(
                row(1, "AD_CLICKED", "{\"notification_id\":\"n-1\",\"campaign_id\":12}")), List.of());
        when(publisher.sendAsync(eq("ad-clicked"), eq("12"), anyString())).thenReturn(sent());

        relay.relay();

        verify(publisher).sendAsync(eq("ad-clicked"), eq("12"), anyString());
        verify(publisher, never()).sendAsync(eq("ad-impressed"), any(), any());
    }

    @Test
    void 묶음_중간에_실패하면_앞의_성공한_행까지만_발행_완료로_표시하고_멈춘다() {
        when(repository.findPendingBatchByEventType("AD_IMPRESSED", 500)).thenReturn(List.of(row(1, 12), row(2, 12), row(3, 12)), List.of());
        when(publisher.sendAsync(eq("ad-impressed"), eq("12"), anyString()))
                .thenReturn(sent())
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("끊김")))
                .thenReturn(sent());

        relay.relay();

        verify(status).markPublishedAll(List.of(1L));
        verify(status, never()).markPublishedAll(List.of(1L, 2L, 3L));
        // 실패 뒤에는 다음 묶음을 읽지 않는다 (순서 유지)
        verify(repository, times(1)).findPendingBatchByEventType("AD_IMPRESSED", 500);
    }

    @Test
    void 클릭_토픽이_실패해도_노출_행은_계속_발행한다() {
        when(repository.findPendingBatchByEventType("AD_CLICKED", 500))
                .thenReturn(List.of(row(1, "AD_CLICKED", "{\"notification_id\":\"n-1\",\"campaign_id\":12}")), List.of());
        when(repository.findPendingBatchByEventType("AD_IMPRESSED", 500)).thenReturn(List.of(row(2, 12)), List.of());
        when(publisher.sendAsync(eq("ad-clicked"), eq("12"), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("클릭 토픽 끊김")));
        when(publisher.sendAsync(eq("ad-impressed"), eq("12"), anyString())).thenReturn(sent());

        relay.relay();

        verify(publisher).sendAsync(eq("ad-impressed"), eq("12"), anyString());
        verify(status).markPublishedAll(List.of(2L));
        verify(status, never()).markPublishedAll(List.of(1L));
    }

    @Test
    void 정리_작업은_하루_지난_발행_완료_행을_지운다() {
        relay.cleanupPublished();

        verify(status).deletePublishedBefore(LocalDateTime.of(2026, 11, 25, 12, 0));
    }

    @Test
    void 깨진_JSON_행은_격리하고_나머지_정상_행은_보낸다() {
        OutboxEvent broken = row(1, 12);
        ReflectionTestUtils.setField(broken, "payload", "{broken");
        when(repository.findPendingBatchByEventType("AD_IMPRESSED", 500)).thenReturn(List.of(broken, row(2, 12)), List.of());
        when(publisher.sendAsync(eq("ad-impressed"), eq("12"), anyString())).thenReturn(sent());

        relay.relay();

        verify(status).markFailed(1L, OutboxEvent.FailureReason.INVALID_JSON);
        verify(publisher, times(1)).sendAsync(eq("ad-impressed"), eq("12"), anyString());
        verify(status).markPublishedAll(List.of(2L));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"campaign_id\":null}", "null", "", "[]"})
    void 캠페인_ID가_없으면_격리한다(String payload) {
        verifyInvalidPayload(payload, OutboxEvent.FailureReason.MISSING_CAMPAIGN_ID);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"campaign_id\":0}", "{\"campaign_id\":-1}",
            "{\"campaign_id\":1.5}", "{\"campaign_id\":\"abc\"}", "{\"campaign_id\":[]}",
            "{\"campaign_id\":9223372036854775808}"})
    void 올바르지_않은_캠페인_ID를_격리한다(String payload) {
        verifyInvalidPayload(payload, OutboxEvent.FailureReason.INVALID_CAMPAIGN_ID);
    }

    private void verifyInvalidPayload(String payload, OutboxEvent.FailureReason reason) {
        OutboxEvent broken = row(1, 12);
        ReflectionTestUtils.setField(broken, "payload", payload);
        when(repository.findPendingBatchByEventType("AD_IMPRESSED", 500)).thenReturn(List.of(broken), List.of());

        relay.relay();

        verify(status).markFailed(1L, reason);
        verify(publisher, never()).sendAsync(any(), any(), any());
        assertThat(broken.getOutboxId()).isEqualTo(1L);
    }
}
