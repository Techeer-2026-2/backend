package com.techeer.backend.domain.outbox.repository;

import com.techeer.backend.domain.outbox.entity.OutboxEvent;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, Long> {

    /** 미발행 행을 outbox_id 순으로 최대 500건. 발행 순서를 맞추기 위해 id 순서를 쓴다. */
    List<OutboxEvent> findTop500ByStatusOrderByOutboxIdAsc(OutboxEvent.Status status);

    /** 재시도나 동시 호출에서도 이미 발행된 기록의 상태를 덮어쓰지 않는다. */
    @Modifying
    @Query("""
            update OutboxEvent o
            set o.status = :failed, o.failureReason = :reason, o.failedAt = :failedAt
            where o.outboxId = :id and o.status = :pending
            """)
    int markFailed(@Param("id") Long id,
            @Param("reason") OutboxEvent.FailureReason reason,
            @Param("failedAt") LocalDateTime failedAt,
            @Param("pending") OutboxEvent.Status pending,
            @Param("failed") OutboxEvent.Status failed);

    /** 이벤트 종류별 미발행 행을 outbox_id 순으로 최대 500건. 한 토픽이 막혀도 다른 토픽의 행은 조회된다. */
    List<OutboxEvent> findTop500ByStatusAndEventTypeOrderByOutboxIdAsc(OutboxEvent.Status status, String eventType);

    /** 발행이 끝난 지 오래된 행을 지운다. 반환값은 지운 행 수. */
    @Modifying
    @Query("delete from OutboxEvent o where o.status = :status and o.publishedAt < :before")
    int deletePublishedBefore(@Param("status") OutboxEvent.Status status, @Param("before") LocalDateTime before);
}
