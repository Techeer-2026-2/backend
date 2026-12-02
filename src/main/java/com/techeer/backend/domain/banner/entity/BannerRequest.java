package com.techeer.backend.domain.banner.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 배너 요청 1건의 기록. request_id 는 클라이언트가 보낸 값(재시도 때 같은 값)이라 직접 넣는다.
 * 같은 request_id 가 다시 오면 PK 충돌로 감지해 다시 고르지 않는다.
 *
 * <p>요청 때는 광고를 고르고 노출 ID(notification_id)와 차감 예정액만 저장한다. 실제 차감과 노출 기록은
 * 화면 확인 API 가 할 때 {@link #confirmedAt} 을 채우면서 한 번만 일어난다.
 * 003 SQL 과 007 SQL 과 열을 맞추기 위해 BaseEntity(updated_at, deleted_at)를 상속하지 않는다.
 */
@Entity
@Table(name = "banner_requests")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class BannerRequest {

    @Id
    @Column(name = "request_id", length = 64)
    private String requestId;

    @Column(name = "target_user_id", nullable = false)
    private Long targetUserId;

    /** 이 요청으로 나간 노출 ID. 후보가 없었으면 null. */
    @Column(name = "notification_id", length = 36)
    private String notificationId;

    /** 고른 캠페인 ID. 후보가 없었으면 null. */
    @Column(name = "campaign_id")
    private Long campaignId;

    /** 확인 때 차감할 금액(원). 후보가 없었으면 null. */
    @Column(name = "charged_amount")
    private Long chargedAmount;

    /** 화면 확인으로 차감·노출 기록이 끝난 시각. 아직 확인 전이면 null. */
    @Column(name = "confirmed_at")
    private LocalDateTime confirmedAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    private BannerRequest(String requestId, Long targetUserId, LocalDateTime createdAt) {
        this.requestId = requestId;
        this.targetUserId = targetUserId;
        this.createdAt = createdAt;
    }

    public static BannerRequest create(String requestId, Long targetUserId, LocalDateTime now) {
        return new BannerRequest(requestId, targetUserId, now);
    }

    /** 광고를 골랐을 때 노출 ID, 캠페인, 차감 예정액을 정한다. 아직 차감하지 않는다. */
    public void issue(String notificationId, Long campaignId, long chargedAmount) {
        this.notificationId = notificationId;
        this.campaignId = campaignId;
        this.chargedAmount = chargedAmount;
    }
}
