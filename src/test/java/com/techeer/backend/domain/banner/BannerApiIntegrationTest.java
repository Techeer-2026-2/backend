package com.techeer.backend.domain.banner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.techeer.backend.TestcontainersConfiguration;
import com.techeer.backend.domain.banner.service.BannerService;
import com.techeer.backend.domain.campaign.entity.Campaign;
import com.techeer.backend.domain.campaign.entity.CampaignStatus;
import com.techeer.backend.domain.campaign.repository.CampaignRepository;
import com.techeer.backend.domain.click.repository.ClickEventRepository;
import com.techeer.backend.domain.impression.entity.AdImpression;
import com.techeer.backend.domain.impression.repository.AdImpressionRepository;
import com.techeer.backend.domain.stats.entity.CampaignStats;
import com.techeer.backend.domain.stats.repository.CampaignStatsRepository;
import com.techeer.backend.domain.user.entity.User;
import com.techeer.backend.domain.user.repository.UserRepository;
import com.techeer.backend.global.exception.BusinessException;
import com.techeer.backend.global.exception.ErrorCode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;

/**
 * 배너 매칭(GET /api/v1/banners/match)과 노출 확인(POST .../confirm)을 실제 PostgreSQL(Testcontainers)에 붙여 검증한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class BannerApiIntegrationTest {

    // 카프카 발행은 목으로 바꿔 클릭 응답(201)을 확정적으로 확인한다 (실제 카프카 동작은 EventPublisherTest 와 통합 테스트에서 본다).
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private com.techeer.backend.domain.outbox.EventPublisher eventPublisher;

    private static final String AGE_20S = "20s";
    private static final String AGE_30S = "30s";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private CampaignRepository campaignRepository;

    @Autowired
    private AdImpressionRepository adImpressionRepository;

    @Autowired
    private CampaignStatsRepository campaignStatsRepository;

    @Autowired
    private ClickEventRepository clickEventRepository;

    @Autowired
    private BannerService bannerService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @AfterEach
    void tearDown() {
        clickEventRepository.deleteAll();
        campaignStatsRepository.deleteAll();
        adImpressionRepository.deleteAll();
        jdbcTemplate.update("DELETE FROM banner_requests");
        campaignRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    @DisplayName("연령대가 맞는 진행 중 캠페인을 배너로 돌려주되, 확인 전에는 노출을 기록하지 않는다")
    void matchesActiveCampaignByAgeGroup() throws Exception {
        User user = saveUser(AGE_20S);
        Campaign campaign = saveCampaign(AGE_20S, CampaignStatus.ACTIVE, daysFromNow(-1), daysFromNow(1));

        String responseBody = mockMvc.perform(matchRequest(user.getUserId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.campaignId").value(campaign.getCampaignId()))
                .andExpect(jsonPath("$.title").value(campaign.getTitle()))
                .andExpect(jsonPath("$.linkUrl").value(campaign.getLinkUrl()))
                .andReturn().getResponse().getContentAsString();
        String notificationId = JsonPath.read(responseBody, "$.notificationId");

        assertThat(adImpressionRepository.count()).isZero();
        assertThat(campaignRepository.findById(campaign.getCampaignId()).orElseThrow().getSpentTotal()).isZero();

        confirm(user.getUserId(), notificationId).andExpect(status().isOk());

        AdImpression impression = adImpressionRepository.findById(notificationId).orElseThrow();
        assertThat(impression.getCampaignId()).isEqualTo(campaign.getCampaignId());
        assertThat(impression.getUserId()).isEqualTo(user.getUserId());
        CampaignStats stats = campaignStatsRepository.findById(campaign.getCampaignId()).orElseThrow();
        assertThat(stats.getSentCount()).isEqualTo(1);
        assertThat(stats.getClickCount()).isZero();
    }

    @Test
    @DisplayName("매칭마다 새 notificationId 가 발급되고, 확인한 노출만 노출 수가 된다")
    void eachMatchIsANewImpressionAndOnlyConfirmedOnesCount() throws Exception {
        User user = saveUser(AGE_20S);
        Campaign campaign = saveCampaign(AGE_20S, CampaignStatus.ACTIVE, daysFromNow(-1), daysFromNow(1));

        String first = notificationIdOf(mockMvc.perform(matchRequest(user.getUserId()))
                .andExpect(status().isOk()).andReturn());
        String second = notificationIdOf(mockMvc.perform(matchRequest(user.getUserId()))
                .andExpect(status().isOk()).andReturn());
        assertThat(first).isNotEqualTo(second);
        assertThat(adImpressionRepository.count()).isZero();

        confirm(user.getUserId(), first).andExpect(status().isOk());
        assertThat(adImpressionRepository.count()).isEqualTo(1);
        assertThat(campaignStatsRepository.findById(campaign.getCampaignId()).orElseThrow().getSentCount())
                .isEqualTo(1);
    }

    @Test
    @DisplayName("같은 요청 ID 로 다시 매칭하면 같은 노출 ID 를 받고 예산은 한 번도 깎이지 않는다")
    void sameRequestIdReturnsSameNotificationWithoutCharge() throws Exception {
        User user = saveUser(AGE_20S);
        Campaign campaign = saveCampaign(AGE_20S, CampaignStatus.ACTIVE, daysFromNow(-1), daysFromNow(1));
        String requestId = UUID.randomUUID().toString();

        String first = notificationIdOf(mockMvc.perform(matchRequest(user.getUserId(), requestId))
                .andExpect(status().isOk()).andReturn());
        String retry = notificationIdOf(mockMvc.perform(matchRequest(user.getUserId(), requestId))
                .andExpect(status().isOk()).andReturn());

        assertThat(retry).isEqualTo(first);
        assertThat(campaignRepository.findById(campaign.getCampaignId()).orElseThrow().getSpentTotal()).isZero();
    }

    @Test
    @DisplayName("다른 연령대, 진행 중이 아닌 상태, 기간 밖의 캠페인은 매칭되지 않아 204 를 돌려준다")
    void returnsNoContentWhenNothingMatches() throws Exception {
        User user = saveUser(AGE_20S);
        saveCampaign(AGE_30S, CampaignStatus.ACTIVE, daysFromNow(-1), daysFromNow(1));
        saveCampaign(AGE_20S, CampaignStatus.PAUSED, daysFromNow(-1), daysFromNow(1));
        saveCampaign(AGE_20S, CampaignStatus.ACTIVE, daysFromNow(-3), daysFromNow(-1));
        saveCampaign(AGE_20S, CampaignStatus.ACTIVE, daysFromNow(1), daysFromNow(3));

        mockMvc.perform(matchRequest(user.getUserId()))
                .andExpect(status().isNoContent());

        assertThat(adImpressionRepository.count()).isZero();
        assertThat(campaignStatsRepository.count()).isZero();
    }

    @Test
    @DisplayName("노출 기간이 비어 있는 캠페인은 기간 제한 없이 매칭된다")
    void matchesCampaignWithoutPeriod() throws Exception {
        User user = saveUser(AGE_20S);
        Campaign campaign = saveCampaign(AGE_20S, CampaignStatus.ACTIVE, null, null);

        mockMvc.perform(matchRequest(user.getUserId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.campaignId").value(campaign.getCampaignId()));
    }

    @Test
    @DisplayName("확인한 배너의 notificationId 로 클릭을 기록할 수 있다")
    void confirmedBannerCanBeClicked() throws Exception {
        User user = saveUser(AGE_20S);
        Campaign campaign = saveCampaign(AGE_20S, CampaignStatus.ACTIVE, daysFromNow(-1), daysFromNow(1));

        String notificationId = notificationIdOf(mockMvc.perform(matchRequest(user.getUserId()))
                .andReturn());
        confirm(user.getUserId(), notificationId).andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/clicks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"notificationId\": \"" + notificationId + "\"}"))
                .andExpect(status().isCreated());

        CampaignStats stats = campaignStatsRepository.findById(campaign.getCampaignId()).orElseThrow();
        assertThat(stats.getSentCount()).isEqualTo(1);
        // 클릭은 요청 경로에서 DB 집계를 하지 않고 Kafka 로 보낸다. 집계는 ClickHouse 와 재계산이 맡는다.
        assertThat(stats.getClickCount()).isZero();
    }

    @Test
    @DisplayName("확인하지 않은 배너는 클릭을 기록할 수 없다 (노출 기록이 없으므로 404)")
    void unconfirmedBannerCannotBeClicked() throws Exception {
        User user = saveUser(AGE_20S);
        saveCampaign(AGE_20S, CampaignStatus.ACTIVE, daysFromNow(-1), daysFromNow(1));
        String notificationId = notificationIdOf(mockMvc.perform(matchRequest(user.getUserId())).andReturn());

        mockMvc.perform(post("/api/v1/clicks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"notificationId\": \"" + notificationId + "\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("존재하지 않는 회원은 404 를 돌려준다")
    void unknownUserReturnsNotFound() throws Exception {
        mockMvc.perform(matchRequest(999_999L))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("USER_NOT_FOUND"));
    }

    @Test
    @DisplayName("회원 식별 헤더가 없거나 숫자가 아니면 400 을 돌려준다")
    void missingOrInvalidMemberIdReturnsBadRequest() throws Exception {
        mockMvc.perform(get("/api/v1/banners/match").header("X-Request-Id", UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_MEMBER_ID"));

        mockMvc.perform(get("/api/v1/banners/match").header("X-Member-Id", "abc").header("X-Request-Id", UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_MEMBER_ID"));
    }

    @Test
    @DisplayName("연령대를 입력하지 않은 회원은 맞는 캠페인이 있어도 204 이고 노출을 기록하지 않는다")
    void userWithoutAgeGroupGetsNoBanner() throws Exception {
        User user = userRepository.save(User.create(uniqueEmail(), "hash", "나이 미입력"));
        saveTargetedCampaign(Set.of(AGE_20S), Set.of("all"), daysFromNow(-1), daysFromNow(1));

        mockMvc.perform(matchRequest(user.getUserId()))
                .andExpect(status().isNoContent());

        assertThat(adImpressionRepository.count()).isZero();
    }

    @Test
    @DisplayName("유저 성별이 캠페인 성별 목록에 없으면 노출하지 않는다")
    void doesNotMatchWhenGenderDiffers() throws Exception {
        User maleUser = saveUser(AGE_20S, "male");
        saveTargetedCampaign(Set.of(AGE_20S), Set.of("female"), daysFromNow(-1), daysFromNow(1));

        mockMvc.perform(matchRequest(maleUser.getUserId()))
                .andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("성별이 all 이면 성별과 상관없이 노출한다")
    void allGenderMatchesAnyUser() throws Exception {
        User maleUser = saveUser(AGE_20S, "male");
        Campaign campaign = saveTargetedCampaign(Set.of(AGE_20S), Set.of("all"), daysFromNow(-1), daysFromNow(1));

        mockMvc.perform(matchRequest(maleUser.getUserId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.campaignId").value(campaign.getCampaignId()));
    }

    @Test
    @DisplayName("확인할 때 경쟁 입찰가로 차감액을 정해 기록하고 예산에서 뺀다")
    void chargesBySecondBidWhenConfirmed() throws Exception {
        User user = saveUser(AGE_20S);
        Campaign high = saveBidCampaign(AGE_20S, 100_000, 50);
        Campaign low = saveBidCampaign(AGE_20S, 100_000, 30);

        List<String> notificationIds = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            notificationIds.add(notificationIdOf(mockMvc.perform(matchRequest(user.getUserId()))
                    .andExpect(status().isOk()).andReturn()));
        }
        assertThat(campaignRepository.findById(high.getCampaignId()).orElseThrow().getSpentTotal()).isZero();
        assertThat(campaignRepository.findById(low.getCampaignId()).orElseThrow().getSpentTotal()).isZero();

        for (String notificationId : notificationIds) {
            confirm(user.getUserId(), notificationId).andExpect(status().isOk());
        }

        List<AdImpression> impressions = adImpressionRepository.findAll();
        assertThat(impressions).hasSize(40);
        long highSpent = 0;
        long lowSpent = 0;
        for (AdImpression impression : impressions) {
            if (impression.getCampaignId().equals(high.getCampaignId())) {
                assertThat(impression.getChargedAmount()).isEqualTo(31);
                highSpent += 31;
            } else {
                assertThat(impression.getChargedAmount()).isEqualTo(30);
                lowSpent += 30;
            }
        }
        assertThat(campaignRepository.findById(high.getCampaignId()).orElseThrow().getSpentTotal()).isEqualTo(highSpent);
        assertThat(campaignRepository.findById(low.getCampaignId()).orElseThrow().getSpentTotal()).isEqualTo(lowSpent);
    }

    @Test
    @DisplayName("같은 노출을 여러 번 확인해도 한 번만 차감하고 한 번만 기록한다")
    void confirmingTwiceChargesOnce() throws Exception {
        User user = saveUser(AGE_20S);
        Campaign campaign = saveCampaign(AGE_20S, CampaignStatus.ACTIVE, daysFromNow(-1), daysFromNow(1));
        String notificationId = notificationIdOf(mockMvc.perform(matchRequest(user.getUserId())).andReturn());

        confirm(user.getUserId(), notificationId).andExpect(status().isOk());
        confirm(user.getUserId(), notificationId).andExpect(status().isOk());

        assertThat(adImpressionRepository.count()).isEqualTo(1);
        assertThat(campaignRepository.findById(campaign.getCampaignId()).orElseThrow().getSpentTotal()).isEqualTo(50);
        assertThat(campaignStatsRepository.findById(campaign.getCampaignId()).orElseThrow().getSentCount())
                .isEqualTo(1);
    }

    @Test
    @DisplayName("다른 회원의 노출은 확인할 수 없고 404 이며, 예산도 노출도 바뀌지 않는다")
    void anotherMembersImpressionCannotBeConfirmed() throws Exception {
        User owner = saveUser(AGE_20S);
        User stranger = saveUser(AGE_20S);
        Campaign campaign = saveCampaign(AGE_20S, CampaignStatus.ACTIVE, daysFromNow(-1), daysFromNow(1));
        String notificationId = notificationIdOf(mockMvc.perform(matchRequest(owner.getUserId())).andReturn());

        confirm(stranger.getUserId(), notificationId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IMPRESSION_NOT_FOUND"));

        assertThat(adImpressionRepository.count()).isZero();
        assertThat(campaignRepository.findById(campaign.getCampaignId()).orElseThrow().getSpentTotal()).isZero();
    }

    @Test
    @DisplayName("없는 notificationId 를 확인하면 404 를 돌려준다")
    void unknownNotificationIdIsNotFound() throws Exception {
        User user = saveUser(AGE_20S);

        confirm(user.getUserId(), UUID.randomUUID().toString())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IMPRESSION_NOT_FOUND"));
    }

    @Test
    @DisplayName("확인할 때 예산이 모자라면 409 이고 노출을 남기지 않으며, 다시 확인해도 409 다")
    void confirmFailsWhenBudgetRunsOutAfterMatch() throws Exception {
        User user = saveUser(AGE_20S);
        Campaign campaign = saveBidCampaign(AGE_20S, 100, 50);
        String notificationId = notificationIdOf(mockMvc.perform(matchRequest(user.getUserId())).andReturn());
        // 매칭 뒤 다른 광고가 예산을 먼저 써서 남은 예산(40)이 차감액(50)보다 작아진 상황
        jdbcTemplate.update("UPDATE campaigns SET spent_total = 60 WHERE campaign_id = ?", campaign.getCampaignId());

        confirm(user.getUserId(), notificationId)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BANNER_NOT_CONFIRMABLE"));
        confirm(user.getUserId(), notificationId)
                .andExpect(status().isConflict());

        assertThat(adImpressionRepository.count()).isZero();
        assertThat(campaignRepository.findById(campaign.getCampaignId()).orElseThrow().getSpentTotal()).isEqualTo(60);
    }

    @Test
    @DisplayName("매칭 뒤 캠페인이 중지되면 확인은 409 이고 차감하지 않는다")
    void confirmFailsWhenCampaignPausedAfterMatch() throws Exception {
        User user = saveUser(AGE_20S);
        Campaign campaign = saveCampaign(AGE_20S, CampaignStatus.ACTIVE, daysFromNow(-1), daysFromNow(1));
        String notificationId = notificationIdOf(mockMvc.perform(matchRequest(user.getUserId())).andReturn());
        jdbcTemplate.update("UPDATE campaigns SET status = 'PAUSED' WHERE campaign_id = ?", campaign.getCampaignId());

        confirm(user.getUserId(), notificationId)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BANNER_NOT_CONFIRMABLE"));

        assertThat(adImpressionRepository.count()).isZero();
        assertThat(campaignRepository.findById(campaign.getCampaignId()).orElseThrow().getSpentTotal()).isZero();
    }

    @Test
    @DisplayName("동시에 매칭 뒤 동시에 확인해도 예산을 넘겨 차감하지 않는다")
    void doesNotOverspendUnderConcurrency() throws Exception {
        User user = saveUser(AGE_20S);
        Campaign campaign = saveBidCampaign(AGE_20S, 500, 50); // 정확히 10번 확인할 예산
        int requests = 30;

        List<String> notificationIds = new ArrayList<>();
        for (int i = 0; i < requests; i++) {
            notificationIds.add(bannerService.matchBanner(user.getUserId(), UUID.randomUUID().toString())
                    .orElseThrow().notificationId());
        }

        ExecutorService pool = Executors.newFixedThreadPool(10);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (String notificationId : notificationIds) {
            results.add(pool.submit(() -> {
                start.await();
                try {
                    bannerService.confirmImpression(user.getUserId(), notificationId);
                    return true;
                } catch (BusinessException e) {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BANNER_NOT_CONFIRMABLE);
                    return false;
                }
            }));
        }
        long confirmed = 0;
        try {
            start.countDown();
            for (Future<Boolean> result : results) {
                if (result.get(30, TimeUnit.SECONDS)) {
                    confirmed++;
                }
            }
        } finally {
            // 실패해도 남은 작업을 취소하고 종료를 기다린 뒤에 DB 정리가 실행되도록 한다.
            results.forEach(future -> future.cancel(true));
            pool.shutdownNow();
            pool.awaitTermination(30, TimeUnit.SECONDS);
        }

        assertThat(confirmed).isEqualTo(10);
        assertThat(adImpressionRepository.count()).isEqualTo(10);
        assertThat(campaignRepository.findById(campaign.getCampaignId()).orElseThrow().getSpentTotal()).isEqualTo(500);
    }

    @Test
    @DisplayName("연령대 목록 중 하나와 맞고 성별도 맞으면 노출한다")
    void matchesWhenAgeIsOneOfSeveralAndGenderMatches() throws Exception {
        User user = saveUser(AGE_30S, "female");
        Campaign campaign = saveTargetedCampaign(Set.of(AGE_20S, AGE_30S), Set.of("female"),
                daysFromNow(-1), daysFromNow(1));

        mockMvc.perform(matchRequest(user.getUserId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.campaignId").value(campaign.getCampaignId()));
    }

    private String notificationIdOf(org.springframework.test.web.servlet.MvcResult result) throws Exception {
        return JsonPath.read(result.getResponse().getContentAsString(), "$.notificationId");
    }

    private org.springframework.test.web.servlet.ResultActions confirm(Long memberId, String notificationId)
            throws Exception {
        return mockMvc.perform(post("/api/v1/banners/impressions/" + notificationId + "/confirm")
                .header("X-Member-Id", String.valueOf(memberId)));
    }

    private Campaign saveBidCampaign(String ageGroup, long totalBudget, long bidPrice) {
        return campaignRepository.save(Campaign.builder()
                .userId(1L)
                .title("입찰 " + bidPrice)
                .body("본문")
                .imageUrl("https://example.com/banner.png")
                .ageGroups(Set.of(ageGroup)).genders(Set.of("all"))
                .timeStart(daysFromNow(-1))
                .timeEnd(daysFromNow(1))
                .status(CampaignStatus.ACTIVE)
                .totalBudget(totalBudget).bidPrice(bidPrice).targetClicks(100)
                .build());
    }

    private User saveUser(String ageGroup, String gender) {
        User user = User.create(uniqueEmail(), "hash", "청취자");
        user.changeDemographics(ageGroup, gender);
        return userRepository.save(user);
    }

    private String uniqueEmail() {
        return UUID.randomUUID() + "@techeer.com";
    }

    private Campaign saveTargetedCampaign(Set<String> ageGroups, Set<String> genders,
            LocalDateTime timeStart, LocalDateTime timeEnd) {
        return campaignRepository.save(Campaign.builder()
                .userId(1L)
                .title("출근길 커피 1+1")
                .body("오전 9시 전 주문 시 1+1")
                .imageUrl("https://example.com/banner.png")
                .linkUrl("https://example.com/coffee")
                .ageGroups(ageGroups)
                .genders(genders)
                .timeStart(timeStart)
                .timeEnd(timeEnd)
                .status(CampaignStatus.ACTIVE)
                .totalBudget(100_000).bidPrice(50).targetClicks(300)
                .build());
    }

    private User saveUser(String ageGroup) {
        return saveUser(ageGroup, "female");
    }

    private Campaign saveCampaign(String ageGroup, CampaignStatus status,
            LocalDateTime timeStart, LocalDateTime timeEnd) {
        return campaignRepository.save(Campaign.builder()
                .userId(1L)
                .title("출근길 커피 1+1")
                .body("오전 9시 전 주문 시 1+1")
                .imageUrl("https://example.com/banner.png")
                .linkUrl("https://example.com/coffee")
                .ageGroups(Set.of(ageGroup)).genders(Set.of("all"))
                .timeStart(timeStart)
                .timeEnd(timeEnd)
                .status(status)
                .totalBudget(100_000).bidPrice(50).targetClicks(300)
                .build());
    }

    private LocalDateTime daysFromNow(int days) {
        return LocalDateTime.now().plusDays(days);
    }

    private RequestBuilder matchRequest(Long memberId) {
        return matchRequest(memberId, UUID.randomUUID().toString());
    }

    private RequestBuilder matchRequest(Long memberId, String requestId) {
        return get("/api/v1/banners/match")
                .header("X-Member-Id", String.valueOf(memberId))
                .header("X-Request-Id", requestId);
    }
}
