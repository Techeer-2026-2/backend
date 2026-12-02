package com.techeer.backend.domain.banner.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.techeer.backend.domain.banner.dto.BannerResponse;
import com.techeer.backend.domain.banner.entity.BannerRequest;
import com.techeer.backend.domain.banner.repository.BannerRequestRepository;
import com.techeer.backend.domain.campaign.entity.Campaign;
import com.techeer.backend.domain.campaign.entity.CampaignStatus;
import com.techeer.backend.domain.campaign.repository.CampaignRepository;
import com.techeer.backend.domain.impression.entity.AdImpression;
import com.techeer.backend.domain.impression.repository.AdImpressionRepository;
import com.techeer.backend.domain.outbox.dto.AdEventPayload;
import com.techeer.backend.domain.outbox.entity.OutboxEvent;
import com.techeer.backend.domain.outbox.repository.OutboxEventRepository;
import com.techeer.backend.domain.stats.repository.CampaignStatsRepository;
import com.techeer.backend.domain.user.entity.User;
import com.techeer.backend.domain.user.repository.UserRepository;
import com.techeer.backend.global.exception.BusinessException;
import com.techeer.backend.global.exception.ErrorCode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 연령대 매칭 배너 노출. 두 단계로 나눈다.
 *
 * <ol>
 *   <li>매칭 ({@link #matchBanner}): 회원의 연령대·성별에 맞는 광고 1개를 고르고 노출 ID 를 발급한다.
 *       예산은 깎지 않고, 노출 기록도 만들지 않는다. 고른 캠페인과 차감 예정액만 banner_requests 에 남긴다.</li>
 *   <li>확인 ({@link #confirmImpression}): 프론트가 화면에 실제로 보였다고 알려 오면 그때 예산을 차감하고,
 *       노출 기록과 아웃박스(Kafka 발행용)를 남긴다. 확인은 노출 1건당 한 번만 차감된다.</li>
 * </ol>
 * 같은 요청 ID 의 재시도는 저장된 결과를 돌려주고, 같은 노출 ID 의 재확인은 아무것도 다시 하지 않는다.
 */
@Service
@RequiredArgsConstructor
public class BannerService {

    private static final DateTimeFormatter EVENT_AT_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final UserRepository userRepository;
    private final CampaignRepository campaignRepository;
    private final AdImpressionRepository adImpressionRepository;
    private final CampaignStatsRepository campaignStatsRepository;
    private final BannerRequestRepository bannerRequestRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /**
     * 같은 요청 ID 의 재시도면 저장된 결과를 돌려준다. 처음 요청이면 후보 중 입찰가에 비례한 확률로 1개를 고른다.
     * 예산은 깎지 않는다. 차감은 화면 확인({@link #confirmImpression})에서 한다.
     *
     * @param memberId  배너를 볼 음악 앱 회원 ID (users.user_id)
     * @param requestId 요청 ID (재시도는 같은 값)
     * @return 매칭되는, 예산이 남은 진행 중 캠페인이 없거나 회원이 연령대를 입력하지 않았으면 empty
     * @throws BusinessException 없거나 탈퇴한 회원인 경우
     */
    @Transactional
    public Optional<BannerResponse> matchBanner(Long memberId, String requestId) {
        User user = userRepository.findByUserIdAndDeletedAtIsNull(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        // 연령대는 모든 캠페인의 필수 타겟 조건이라, 모르면 맞는 캠페인이 없다.
        if (user.getAgeGroup() == null) {
            return Optional.empty();
        }
        LocalDateTime now = LocalDateTime.now(clock);
        // 요청 ID 를 먼저 넣는다. 이미 있으면 재시도이므로 저장된 결과를 돌려준다.
        if (bannerRequestRepository.insertIfAbsent(requestId, user.getUserId(), now) == 0) {
            return replay(requestId);
        }

        List<Campaign> candidates = new ArrayList<>(campaignRepository.findActiveForTarget(
                user.getAgeGroup(), toGenderCode(user.getGender()), now));
        while (!candidates.isEmpty()) {
            Campaign winner = BidAuction.pick(candidates, ThreadLocalRandom.current().nextDouble());
            long charge = BidAuction.charge(winner, candidates);
            // 남은 예산이 차감액보다 적은 캠페인은 확인 때 실패하므로 지금 후보에서 뺀다.
            if (winner.getRemainingBudget() >= charge) {
                return Optional.of(issue(requestId, winner, charge));
            }
            candidates.remove(winner);
        }
        return Optional.empty();
    }

    /**
     * 화면에 실제로 보인 노출을 확인해 예산을 차감하고 노출을 기록한다.
     *
     * <p>순서: 요청한 회원이 그 노출의 대상인지 확인 → 아직 확인 전인 노출만 확인 완료로 바꿈 → 캠페인이 아직 진행 중이고
     * 예산이 남았는지 확인하며 차감 → 노출 기록·노출 수·아웃박스 저장. 중간에 실패하면 전부 되돌린다.
     *
     * @param memberId       확인을 요청한 회원 ID
     * @param notificationId 매칭 때 받은 노출 ID
     * @throws BusinessException 노출이 없거나 다른 회원의 것이면 IMPRESSION_NOT_FOUND (404),
     *                           캠페인이 중지·종료됐거나 예산이 모자라면 BANNER_NOT_CONFIRMABLE (409)
     */
    @Transactional
    public void confirmImpression(Long memberId, String notificationId) {
        BannerRequest request = bannerRequestRepository.findByNotificationId(notificationId)
                .filter(found -> found.getTargetUserId().equals(memberId))
                .orElseThrow(() -> new BusinessException(ErrorCode.IMPRESSION_NOT_FOUND));
        LocalDateTime now = LocalDateTime.now(clock);
        // 이미 확인된 노출이면 0. 아무것도 하지 않고 끝낸다 (재시도 안전).
        if (bannerRequestRepository.markConfirmed(notificationId, now) == 0) {
            return;
        }

        Long campaignId = request.getCampaignId();
        long charge = request.getChargedAmount();
        Campaign campaign = campaignRepository.findById(campaignId)
                .orElseThrow(() -> new BusinessException(ErrorCode.BANNER_NOT_CONFIRMABLE));
        if (!isServable(campaign, now) || campaignRepository.deductBudget(campaignId, charge) != 1) {
            throw new BusinessException(ErrorCode.BANNER_NOT_CONFIRMABLE);
        }
        User user = userRepository.findByUserIdAndDeletedAtIsNull(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        recordImpression(notificationId, campaign, user, charge, now);
    }

    /**
     * 유저에 저장된 성별 값을 캠페인 성별 코드(male, female)로 맞춘다. 알 수 없는 값이면 빈 문자열.
     *
     * <p>기존 데이터는 F/M 으로 저장돼 있을 수 있어서 둘 다 받는다.
     */
    static String toGenderCode(String gender) {
        if (gender == null) {
            return "";
        }
        return switch (gender.trim().toLowerCase()) {
            case "m", "male" -> "male";
            case "f", "female" -> "female";
            default -> "";
        };
    }

    /** 지금 노출해도 되는 캠페인인지 본다: 진행 중이고, 삭제되지 않았고, 기간 안이어야 한다. */
    private static boolean isServable(Campaign campaign, LocalDateTime now) {
        return campaign.getStatus() == CampaignStatus.ACTIVE
                && campaign.getDeletedAt() == null
                && (campaign.getTimeStart() == null || !campaign.getTimeStart().isAfter(now))
                && (campaign.getTimeEnd() == null || !campaign.getTimeEnd().isBefore(now));
    }

    private BannerResponse issue(String requestId, Campaign campaign, long charge) {
        String notificationId = UUID.randomUUID().toString();
        bannerRequestRepository.findById(requestId).orElseThrow().issue(notificationId, campaign.getCampaignId(), charge);
        return BannerResponse.of(notificationId, campaign);
    }

    private Optional<BannerResponse> replay(String requestId) {
        BannerRequest previous = bannerRequestRepository.findById(requestId).orElseThrow();
        if (previous.getNotificationId() == null) {
            return Optional.empty();
        }
        Campaign campaign = campaignRepository.findById(previous.getCampaignId()).orElseThrow();
        return Optional.of(BannerResponse.of(previous.getNotificationId(), campaign));
    }

    private void recordImpression(String notificationId, Campaign campaign, User user, long charge,
            LocalDateTime now) {
        String ageGroup = orUnknown(user.getAgeGroup());
        String gender = orUnknown(toGenderCode(user.getGender()));

        adImpressionRepository.save(AdImpression.builder()
                .notificationId(notificationId)
                .campaignId(campaign.getCampaignId())
                .userId(user.getUserId())
                .shownAt(now)
                .chargedAmount(charge)
                .ageGroup(blankToNull(ageGroup))
                .gender(blankToNull(gender))
                .build());
        campaignStatsRepository.increaseSentCount(campaign.getCampaignId(), now);
        outboxEventRepository.save(OutboxEvent.create("AD_IMPRESSED", notificationId,
                toPayload(notificationId, campaign, ageGroup, gender, now), now));
    }

    private String toPayload(String notificationId, Campaign campaign, String ageGroup, String gender,
            LocalDateTime now) {
        try {
            return objectMapper.writeValueAsString(new AdEventPayload(
                    notificationId, campaign.getCampaignId(), ageGroup, gender, now.format(EVENT_AT_FORMAT)));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("이벤트 본문 직렬화 실패", e);
        }
    }

    private static String orUnknown(String value) {
        return value == null || value.isBlank() ? "unknown" : value;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() || "unknown".equals(value) ? null : value;
    }
}
