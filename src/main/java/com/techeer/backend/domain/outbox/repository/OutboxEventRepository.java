package com.techeer.backend.domain.outbox.repository;

import com.techeer.backend.domain.outbox.entity.OutboxEvent;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, Long> {

    /** 미발행 행을 outbox_id 순으로 최대 500건. 발행 순서를 맞추기 위해 id 순서를 쓴다. */
    List<OutboxEvent> findTop500ByStatusOrderByOutboxIdAsc(OutboxEvent.Status status);

    /**
     * 대기 행을 id 순으로 최대 limit 건. 상태를 문자열 리터럴로 넣어야 (status, outbox_id) 인덱스를 쓴다.
     * 파라미터로 넘기면 범용 실행 계획이 인덱스를 버려서 조회가 1초를 넘는다 (실측).
     */
    @Query(value = "select * from outbox where status = 'PENDING' order by outbox_id limit :limit", nativeQuery = true)
    List<OutboxEvent> findPendingBatch(@Param("limit") int limit);

    /** 이벤트 종류별 대기 행을 id 순으로 최대 limit 건. 토픽마다 따로 읽어서 한 토픽이 막혀도 다른 토픽은 나간다. */
    @Query(value = "select * from outbox where status = 'PENDING' and event_type = :eventType order by outbox_id limit :limit", nativeQuery = true)
    List<OutboxEvent> findPendingBatchByEventType(@Param("eventType") String eventType, @Param("limit") int limit);

    /** 묶음 발행 완료 처리. 아직 PENDING 인 행만 바꾼다. */
    @Modifying
    @Query("update OutboxEvent o set o.status = :published, o.publishedAt = :now where o.outboxId in :ids and o.status = :pending")
    int markPublishedIn(@Param("ids") Collection<Long> ids, @Param("published") OutboxEvent.Status published,
            @Param("pending") OutboxEvent.Status pending, @Param("now") LocalDateTime now);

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

    /** 발행이 끝난 지 오래된 행을 지운다. 반환값은 지운 행 수. */
    @Modifying
    @Query("delete from OutboxEvent o where o.status = :status and o.publishedAt < :before")
    int deletePublishedBefore(@Param("status") OutboxEvent.Status status, @Param("before") LocalDateTime before);
}
