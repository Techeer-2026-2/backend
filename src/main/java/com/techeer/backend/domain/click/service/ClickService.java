package com.techeer.backend.domain.click.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.techeer.backend.domain.click.dto.ClickEventPayload;
import com.techeer.backend.domain.click.dto.ClickResponse;
import com.techeer.backend.domain.impression.entity.AdImpression;
import com.techeer.backend.domain.impression.repository.AdImpressionRepository;
import com.techeer.backend.global.exception.BusinessException;
import com.techeer.backend.global.exception.ErrorCode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 클릭 기록. 노출을 확인하고 클릭을 아웃박스에 남긴다. 카프카 전송은 릴레이가 한다 (노출과 같은 방식).
 * 중복 제거는 하지 않는다 (재계산이 notification_id 로 한 번만 센다).
 */
@Service
@RequiredArgsConstructor
public class ClickService {

    private static final DateTimeFormatter EVENT_AT_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final AdImpressionRepository adImpressionRepository;
    private final ClickOutboxService clickOutboxService;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /**
     * @param notificationId 클릭한 노출의 알림 ID
     * @return 기록한 클릭 정보
     * @throws BusinessException 노출이 없으면 IMPRESSION_NOT_FOUND
     */
    public ClickResponse recordClick(String notificationId) {
        AdImpression impression = adImpressionRepository.findById(notificationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.IMPRESSION_NOT_FOUND));

        LocalDateTime now = LocalDateTime.now(clock);
        clickOutboxService.save(notificationId, toPayload(impression, now), now);
        return ClickResponse.of(notificationId, impression.getCampaignId(), now);
    }

    private String toPayload(AdImpression impression, LocalDateTime now) {
        try {
            return objectMapper.writeValueAsString(new ClickEventPayload(
                    impression.getNotificationId(),
                    impression.getCampaignId(),
                    orUnknown(impression.getAgeGroup()),
                    orUnknown(impression.getGender()),
                    now.format(EVENT_AT_FORMAT),
                    impression.getUserId()));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("클릭 본문 직렬화 실패", e);
        }
    }

    private static String orUnknown(String value) {
        return value == null || value.isBlank() ? "unknown" : value;
    }
}
