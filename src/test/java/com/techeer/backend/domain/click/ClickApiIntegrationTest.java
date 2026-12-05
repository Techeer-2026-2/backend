package com.techeer.backend.domain.click;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.techeer.backend.TestcontainersConfiguration;
import com.techeer.backend.domain.click.repository.ClickEventRepository;
import com.techeer.backend.domain.impression.entity.AdImpression;
import com.techeer.backend.domain.impression.repository.AdImpressionRepository;
import com.techeer.backend.domain.outbox.EventPublisher;
import com.techeer.backend.domain.outbox.entity.OutboxEvent;
import com.techeer.backend.domain.outbox.repository.OutboxEventRepository;
import com.techeer.backend.domain.stats.repository.CampaignStatsRepository;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;

/**
 * POST /api/v1/clicks 를 검증한다. 클릭은 요청 안에서 아웃박스 행 1건만 쓰고, 카프카 전송은 릴레이가 한다.
 * 릴레이 발행은 목으로 바꿔 실제 카프카 없이 돌린다 (토픽 선택은 OutboxRelayTest 에서 본다).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class ClickApiIntegrationTest {

    private static final String NOTIFICATION_ID = "3f2b8c1e-9a4d-4e7b-8c21-5d6f7a8b9c0d";
    private static final long CAMPAIGN_ID = 10L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AdImpressionRepository adImpressionRepository;

    @Autowired
    private ClickEventRepository clickEventRepository;

    @Autowired
    private CampaignStatsRepository campaignStatsRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @MockitoBean
    private EventPublisher eventPublisher;

    @AfterEach
    void tearDown() {
        outboxEventRepository.deleteAll();
        clickEventRepository.deleteAll();
        campaignStatsRepository.deleteAll();
        adImpressionRepository.deleteAll();
    }

    @Test
    @DisplayName("클릭은 201 로 응답하고 AD_CLICKED 아웃박스 행으로 남는다")
    void clickIsStoredInOutboxAndAcceptedWithCreated() throws Exception {
        saveImpression(NOTIFICATION_ID);

        mockMvc.perform(clickRequest(NOTIFICATION_ID))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.notificationId").value(NOTIFICATION_ID))
                .andExpect(jsonPath("$.campaignId").value(CAMPAIGN_ID))
                .andExpect(jsonPath("$.clickId").doesNotExist());

        List<OutboxEvent> rows = outboxEventRepository.findAll();
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getEventType()).isEqualTo("AD_CLICKED");
        assertThat(rows.get(0).getNotificationId()).isEqualTo(NOTIFICATION_ID);
        assertThat(rows.get(0).getPayload()).contains("\"campaign_id\":" + CAMPAIGN_ID);
    }

    @Test
    @DisplayName("같은 클릭이 다시 와도 201 이고 중복 제거 없이 행을 다시 남긴다 (재계산이 정리)")
    void duplicateClickIsAcceptedAgain() throws Exception {
        saveImpression(NOTIFICATION_ID);

        mockMvc.perform(clickRequest(NOTIFICATION_ID)).andExpect(status().isCreated());
        mockMvc.perform(clickRequest(NOTIFICATION_ID)).andExpect(status().isCreated());

        assertThat(outboxEventRepository.findAll()).hasSize(2);
    }

    @Test
    @DisplayName("클릭은 클릭 기록 표와 캠페인 클릭 수를 건드리지 않는다")
    void clickDoesNotWriteToClickTables() throws Exception {
        saveImpression(NOTIFICATION_ID);

        mockMvc.perform(clickRequest(NOTIFICATION_ID)).andExpect(status().isCreated());

        assertThat(clickEventRepository.count()).isZero();
        assertThat(campaignStatsRepository.findById(CAMPAIGN_ID).map(s -> s.getClickCount()).orElse(0L)).isZero();
    }

    @Test
    @DisplayName("없는 notificationId 는 404 이고 아웃박스에 아무것도 남지 않는다")
    void unknownNotificationReturnsNotFound() throws Exception {
        mockMvc.perform(clickRequest("no-such-notification"))
                .andExpect(status().isNotFound());

        assertThat(outboxEventRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("빈 notificationId 는 400")
    void blankNotificationReturnsBadRequest() throws Exception {
        mockMvc.perform(clickRequest(""))
                .andExpect(status().isBadRequest());
    }

    private void saveImpression(String notificationId) {
        adImpressionRepository.save(AdImpression.builder()
                .notificationId(notificationId)
                .campaignId(CAMPAIGN_ID)
                .userId(100L)
                .shownAt(LocalDateTime.now())
                .ageGroup("20s")
                .gender("female")
                .build());
    }

    private RequestBuilder clickRequest(String notificationId) {
        return post("/api/v1/clicks")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"notificationId\": \"" + notificationId + "\"}");
    }
}
