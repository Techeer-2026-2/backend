package com.techeer.backend.domain.click.service;

import com.techeer.backend.domain.outbox.entity.OutboxEvent;
import com.techeer.backend.domain.outbox.repository.OutboxEventRepository;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 클릭을 아웃박스 행으로 저장하는 짧은 트랜잭션. 카프카 전송은 릴레이가 나중에 한다.
 * 노출과 같은 방식이라 클릭도 DB 에 행 1건이 쌓인다 (요청 경로 DB 쓰기 1건).
 */
@Service
@RequiredArgsConstructor
public class ClickOutboxService {

    private final OutboxEventRepository outboxEventRepository;

    @Transactional
    public void save(String notificationId, String payload, LocalDateTime now) {
        outboxEventRepository.save(OutboxEvent.create("AD_CLICKED", notificationId, payload, now));
    }
}
