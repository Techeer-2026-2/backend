package com.techeer.backend.domain.banner.repository;

import com.techeer.backend.domain.banner.entity.BannerRequest;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface BannerRequestRepository extends JpaRepository<BannerRequest, String> {

    /**
     * 요청 ID 를 넣는다. 이미 있으면 아무것도 하지 않는다(ON CONFLICT DO NOTHING).
     * 반환값 1: 새로 들어감 (처음 요청 → 광고를 고른다). 0: 이미 있음 (재시도 → 저장된 결과를 돌려준다).
     * JPA save 는 같은 ID 를 갱신(merge)하므로 중복 감지에 쓰지 않는다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = "INSERT INTO banner_requests (request_id, target_user_id, notification_id, created_at) "
            + "VALUES (:requestId, :targetUserId, NULL, :now) ON CONFLICT (request_id) DO NOTHING",
            nativeQuery = true)
    int insertIfAbsent(@Param("requestId") String requestId,
                       @Param("targetUserId") Long targetUserId,
                       @Param("now") LocalDateTime now);

    Optional<BannerRequest> findByNotificationId(String notificationId);

    /**
     * 아직 확인되지 않은 노출만 확인 완료로 바꾼다. 조건 검사와 변경이 한 문장이라 동시에 확인이 와도 한 번만 성공한다.
     * 두 번째 요청은 첫 번째 트랜잭션이 끝날 때까지 기다린 뒤 0 을 받는다.
     *
     * @return 이번 호출로 확인 완료로 바꿨으면 1, 이미 확인된 노출이면 0
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = "UPDATE banner_requests SET confirmed_at = :now "
            + "WHERE notification_id = :notificationId AND confirmed_at IS NULL", nativeQuery = true)
    int markConfirmed(@Param("notificationId") String notificationId, @Param("now") LocalDateTime now);
}
