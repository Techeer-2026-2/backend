package com.techeer.backend.domain.outbox.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.techeer.backend.TestcontainersConfiguration;
import com.techeer.backend.domain.outbox.EventPublisher;
import com.techeer.backend.domain.outbox.entity.OutboxEvent;
import com.techeer.backend.domain.outbox.service.OutboxRelay;
import com.techeer.backend.domain.outbox.service.OutboxStatusService;
import com.techeer.backend.global.config.ClockConfig;
import com.techeer.backend.global.config.JpaConfig;
import jakarta.persistence.EntityManager;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.ActiveProfiles;

/** 아웃박스 조회 규칙을 실제 PostgreSQL(Testcontainers)에서 검증한다. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Import({TestcontainersConfiguration.class, JpaConfig.class, ClockConfig.class, OutboxStatusService.class})
class OutboxEventRepositoryTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 26, 12, 0);

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private OutboxStatusService statusService;

    @Autowired
    private Clock clock;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void 저장하면_PENDING_으로_시작하고_발행_완료하면_PUBLISHED_가_된다() {
        OutboxEvent saved = outboxEventRepository.saveAndFlush(
                OutboxEvent.create("AD_IMPRESSED", "n-1", "{\"n\":1}", NOW));
        assertThat(saved.getOutboxId()).isNotNull();
        assertThat(saved.getStatus()).isEqualTo(OutboxEvent.Status.PENDING);

        saved.markPublished(NOW.plusSeconds(1));
        outboxEventRepository.flush();

        OutboxEvent reloaded = outboxEventRepository.findById(saved.getOutboxId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(OutboxEvent.Status.PUBLISHED);
        assertThat(reloaded.getPublishedAt()).isEqualTo(NOW.plusSeconds(1));
    }

    @Test
    void 미발행_행만_outbox_id_순서로_가져온다() {
        OutboxEvent first = outboxEventRepository.saveAndFlush(
                OutboxEvent.create("AD_IMPRESSED", "n-a", "{}", NOW));
        OutboxEvent second = outboxEventRepository.saveAndFlush(
                OutboxEvent.create("AD_IMPRESSED", "n-b", "{}", NOW));
        OutboxEvent third = outboxEventRepository.saveAndFlush(
                OutboxEvent.create("AD_IMPRESSED", "n-c", "{}", NOW));
        third.markPublished(NOW);
        outboxEventRepository.flush();

        List<OutboxEvent> pending = outboxEventRepository
                .findTop500ByStatusOrderByOutboxIdAsc(OutboxEvent.Status.PENDING);

        assertThat(pending).extracting(OutboxEvent::getOutboxId)
                .containsExactly(first.getOutboxId(), second.getOutboxId());
    }

    @Test
    void 깨진_500건을_격리한_뒤_같은_주기에_정상_기록을_발행한다() {
        for (int i = 0; i < 500; i++) {
            outboxEventRepository.save(OutboxEvent.create("AD_IMPRESSED", "broken-" + i, "{broken", NOW));
        }
        OutboxEvent healthy = outboxEventRepository.saveAndFlush(
                OutboxEvent.create("AD_IMPRESSED", "healthy", "{\"campaign_id\":12}", NOW));
        EventPublisher publisher = mock(EventPublisher.class);
        when(publisher.sendAsync(any(), any(), any())).thenReturn(CompletableFuture.completedFuture(null));
        OutboxRelay relay = new OutboxRelay(outboxEventRepository, publisher, statusService, new ObjectMapper(), clock);

        relay.relay();
        entityManager.clear();
        List<OutboxEvent> pending = outboxEventRepository
                .findTop500ByStatusOrderByOutboxIdAsc(OutboxEvent.Status.PENDING);
        assertThat(pending).isEmpty();
        assertThat(outboxEventRepository.findAll().stream()
                .filter(event -> event.getStatus() == OutboxEvent.Status.FAILED).toList())
                .hasSize(500).allSatisfy(event -> {
                    assertThat(event.getFailureReason()).isEqualTo(OutboxEvent.FailureReason.INVALID_JSON);
                    assertThat(event.getFailedAt()).isNotNull();
                    assertThat(event.getPayload()).isEqualTo("{broken");
                });

        relay.relay();
        entityManager.clear();
        verify(publisher, times(1)).sendAsync(any(), any(), any());
        assertThat(outboxEventRepository.findById(healthy.getOutboxId()).orElseThrow().getStatus())
                .isEqualTo(OutboxEvent.Status.PUBLISHED);
    }

    @Test
    void 실패_전환은_중복_호출해도_최초_사유와_시각을_보존하고_발행완료를_덮지_않는다() {
        OutboxEvent broken = outboxEventRepository.saveAndFlush(
                OutboxEvent.create("AD_IMPRESSED", "broken", "{}", NOW));
        int changed = outboxEventRepository.markFailed(broken.getOutboxId(),
                OutboxEvent.FailureReason.MISSING_CAMPAIGN_ID, NOW,
                OutboxEvent.Status.PENDING, OutboxEvent.Status.FAILED);
        int retried = outboxEventRepository.markFailed(broken.getOutboxId(),
                OutboxEvent.FailureReason.INVALID_JSON, NOW.plusSeconds(1),
                OutboxEvent.Status.PENDING, OutboxEvent.Status.FAILED);
        OutboxEvent published = outboxEventRepository.saveAndFlush(
                OutboxEvent.create("AD_IMPRESSED", "published", "{\"campaign_id\":12}", NOW));
        published.markPublished(NOW);
        outboxEventRepository.flush();
        statusService.markFailed(published.getOutboxId(), OutboxEvent.FailureReason.INVALID_JSON);
        statusService.deletePublishedBefore(NOW.plusDays(1));
        entityManager.clear();

        assertThat(changed).isEqualTo(1);
        assertThat(retried).isZero();
        OutboxEvent reloaded = outboxEventRepository.findById(broken.getOutboxId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(OutboxEvent.Status.FAILED);
        assertThat(reloaded.getFailureReason()).isEqualTo(OutboxEvent.FailureReason.MISSING_CAMPAIGN_ID);
        assertThat(reloaded.getFailedAt()).isEqualTo(NOW);
        assertThat(outboxEventRepository.findById(published.getOutboxId())).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void 기존_스키마에_SQL을_두_번_적용해도_기존_행이_보존된다(boolean hasStatusCheck) throws SQLException {
        // Hibernate가 사용하는 스키마를 변경하지 않고, 독립된 스키마에서 기존 배포 SQL부터 검증한다.
        try (Connection connection = jdbc.getDataSource().getConnection()) {
            connection.setAutoCommit(false);
            try {
                JdbcTemplate isolated = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
                isolated.execute("CREATE SCHEMA outbox_migration_test");
                isolated.execute("SET LOCAL search_path TO outbox_migration_test");
                new ResourceDatabasePopulator(new FileSystemResource("docs/sql/ad-pipeline/002_outbox.sql"))
                        .populate(connection);
                if (hasStatusCheck) {
                    isolated.execute("""
                            ALTER TABLE outbox ADD CONSTRAINT outbox_status_check
                            CHECK (status IN ('PENDING', 'PUBLISHED'))
                            """);
                }
                isolated.update("""
                        INSERT INTO outbox (event_type, notification_id, payload, status, created_at)
                        VALUES ('AD_IMPRESSED', 'legacy-pending', '{}', 'PENDING', CURRENT_TIMESTAMP),
                               ('AD_IMPRESSED', 'legacy-published', '{}', 'PUBLISHED', CURRENT_TIMESTAMP)
                        """);
                var migration = new ResourceDatabasePopulator(
                        new FileSystemResource("docs/sql/ad-pipeline/007_outbox_failure.sql"));
                migration.populate(connection);
                migration.populate(connection);

                assertThat(isolated.queryForList("SELECT status FROM outbox ORDER BY outbox_id", String.class))
                        .containsExactly("PENDING", "PUBLISHED");
                assertThat(isolated.queryForObject("""
                        SELECT count(*) FROM outbox WHERE failure_reason IS NULL AND failed_at IS NULL
                        """, Integer.class)).isEqualTo(2);
                assertThat(isolated.update("""
                        UPDATE outbox SET status = 'FAILED', failure_reason = 'INVALID_JSON', failed_at = CURRENT_TIMESTAMP
                        WHERE status = 'PENDING'
                        """)).isEqualTo(1);
            } finally {
                connection.rollback();
            }
        }
    }
}
