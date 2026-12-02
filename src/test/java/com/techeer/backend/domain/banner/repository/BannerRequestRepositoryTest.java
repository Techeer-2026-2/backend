package com.techeer.backend.domain.banner.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.techeer.backend.TestcontainersConfiguration;
import com.techeer.backend.domain.banner.entity.BannerRequest;
import com.techeer.backend.global.config.ClockConfig;
import com.techeer.backend.global.config.JpaConfig;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/** 요청 ID 중복 제거, 노출 ID 발급, 확인 완료 표시가 실제 PostgreSQL 에서 맞게 동작하는지 본다. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Import({TestcontainersConfiguration.class, JpaConfig.class, ClockConfig.class})
class BannerRequestRepositoryTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 26, 12, 0);

    @Autowired
    private BannerRequestRepository bannerRequestRepository;

    @Test
    void 같은_요청_ID_두_번째는_0을_돌려주고_행은_하나다() {
        assertThat(bannerRequestRepository.insertIfAbsent("req-1", 7L, NOW)).isEqualTo(1);
        assertThat(bannerRequestRepository.insertIfAbsent("req-1", 7L, NOW)).isEqualTo(0);

        assertThat(bannerRequestRepository.count()).isEqualTo(1);
    }

    @Test
    void 노출_ID_와_캠페인_차감액은_나중에_채울_수_있고_후보가_없으면_null_이다() {
        bannerRequestRepository.insertIfAbsent("req-2", 7L, NOW);
        bannerRequestRepository.insertIfAbsent("req-3", 8L, NOW);

        BannerRequest withImpression = bannerRequestRepository.findById("req-2").orElseThrow();
        withImpression.issue("n-100", 10L, 50L);
        bannerRequestRepository.flush();

        BannerRequest saved = bannerRequestRepository.findById("req-2").orElseThrow();
        assertThat(saved.getNotificationId()).isEqualTo("n-100");
        assertThat(saved.getCampaignId()).isEqualTo(10L);
        assertThat(saved.getChargedAmount()).isEqualTo(50L);
        assertThat(saved.getConfirmedAt()).isNull();
        assertThat(bannerRequestRepository.findById("req-3").orElseThrow().getNotificationId()).isNull();
    }

    @Test
    void 확인_표시는_아직_확인되지_않은_노출에만_한_번_성공한다() {
        bannerRequestRepository.insertIfAbsent("req-4", 7L, NOW);
        bannerRequestRepository.findById("req-4").orElseThrow().issue("n-200", 10L, 50L);
        bannerRequestRepository.flush();

        assertThat(bannerRequestRepository.markConfirmed("n-200", NOW)).isEqualTo(1);
        assertThat(bannerRequestRepository.markConfirmed("n-200", NOW.plusMinutes(1))).isEqualTo(0);
        assertThat(bannerRequestRepository.findByNotificationId("n-200").orElseThrow().getConfirmedAt())
                .isEqualTo(NOW);
    }
}
