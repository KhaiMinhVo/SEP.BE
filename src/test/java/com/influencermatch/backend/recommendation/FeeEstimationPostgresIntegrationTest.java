package com.influencermatch.backend.recommendation;

import static org.assertj.core.api.Assertions.assertThat;

import com.influencermatch.backend.brand.enums.Platform;
import com.influencermatch.backend.campaign.dto.CampaignDeliverable;
import com.influencermatch.backend.campaign.model.Campaign;
import com.influencermatch.backend.creator.dto.RecommendationCandidateProjection;
import com.influencermatch.backend.creator.enums.MetricDataStatus;
import com.influencermatch.backend.creator.model.Creator;
import com.influencermatch.backend.creator.model.PublicCreatorMetric;
import com.influencermatch.backend.creator.repository.CreatorRepository;
import com.influencermatch.backend.creator.repository.PublicCreatorMetricRepository;
import com.influencermatch.backend.recommendation.dto.FeeEstimateDto;
import com.influencermatch.backend.recommendation.dto.FeeEstimateSource;
import com.influencermatch.backend.recommendation.model.MarketFeeBenchmark;
import com.influencermatch.backend.recommendation.repository.MarketFeeBenchmarkRepository;
import com.influencermatch.backend.recommendation.service.FeeEstimationService;
import com.influencermatch.backend.support.PostgresApiTestSupport;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class FeeEstimationPostgresIntegrationTest extends PostgresApiTestSupport {

  @Autowired private FeeEstimationService feeEstimationService;
  @Autowired private CreatorRepository creatorRepository;
  @Autowired private PublicCreatorMetricRepository metricRepository;
  @Autowired private MarketFeeBenchmarkRepository benchmarkRepository;

  @BeforeEach
  void resetCohortCache() {
    feeEstimationService.clearCohortCache();
  }

  @Test
  void flywayV75ExistsAndLatestMetricCteExcludesStaleLatestSnapshotsAndCalibratesPercentile() {
    String table =
        jdbc.queryForObject("select to_regclass('public.market_fee_benchmark')::text", String.class);
    assertThat(table).isEqualTo("market_fee_benchmark");

    benchmarkRepository.saveAndFlush(
        MarketFeeBenchmark.builder()
            .platform("TIKTOK")
            .contentType("VIDEO")
            .followerMin(10_000L)
            .followerMax(100_000L)
            .minVnd(1_000_000L)
            .maxVnd(3_000_000L)
            .sourceName("TCC SME Benchmark PG Test")
            .sourceUrl("https://tcc-agency.com")
            .updatedAt(LocalDateTime.now())
            .isActive(true)
            .build());

    // Target creator with 50k followers and 75k avgViews
    Creator target = saveCreator("TIKTOK", false);
    saveMetric(target, 50_000L, 75_000L, MetricDataStatus.FRESH, LocalDateTime.now().minusDays(1));

    // 10 valid FRESH comparable creators: 7 below (10k..40k), 3 above (100k..120k)
    List<Creator> cohort = new ArrayList<>();
    for (int i = 0; i < 7; i++) {
      Creator c = saveCreator("TIKTOK", false);
      saveMetric(c, 20_000L + i * 5_000L, 10_000L + i * 5_000L, MetricDataStatus.FRESH, LocalDateTime.now().minusDays(2));
      cohort.add(c);
    }
    for (int i = 0; i < 3; i++) {
      Creator c = saveCreator("TIKTOK", false);
      saveMetric(c, 60_000L + i * 10_000L, 100_000L + i * 10_000L, MetricDataStatus.FRESH, LocalDateTime.now().minusDays(2));
      cohort.add(c);
    }

    // Creator whose OLD snapshot was FRESH, but LATEST snapshot is STALE -> must be EXCLUDED by CTE
    Creator staleLatest = saveCreator("TIKTOK", false);
    saveMetric(staleLatest, 50_000L, 5_000L, MetricDataStatus.FRESH, LocalDateTime.now().minusDays(10));
    saveMetric(staleLatest, 50_000L, 5_000L, MetricDataStatus.STALE, LocalDateTime.now().minusHours(1));

    Campaign campaign =
        Campaign.builder()
            .deliverables(List.of(new CampaignDeliverable(Platform.TIKTOK, "VIDEO", 1)))
            .build();

    RecommendationCandidateProjection proj = projection(target.getId(), "TIKTOK", 50_000L, 75_000L);
    var ctx = feeEstimationService.prepareBatchContext(List.of(proj));
    FeeEstimateDto dto = feeEstimationService.estimate(campaign, proj, ctx);

    assertThat(dto.getSource()).isEqualTo(FeeEstimateSource.MARKET_BENCHMARK);
    assertThat(dto.getEstimatedFeeVnd()).isEqualTo(2_400_000L);
    assertThat(dto.getMinFeeVnd()).isEqualTo(1_000_000L);
    assertThat(dto.getMaxFeeVnd()).isEqualTo(3_000_000L);
    assertThat(dto.getBasis()).contains("P=0.70").contains("cohort=10");
  }

  private Creator saveCreator(String platform, boolean hidden) {
    return creatorRepository.saveAndFlush(
        Creator.builder()
            .platform(platform)
            .externalId(UUID.randomUUID().toString())
            .userName("pg_creator_" + UUID.randomUUID().toString().substring(0, 8))
            .discoveryHidden(hidden)
            .build());
  }

  private void saveMetric(
      Creator c, long followers, long avgViews, MetricDataStatus status, LocalDateTime collectedAt) {
    metricRepository.saveAndFlush(
        PublicCreatorMetric.builder()
            .creator(c)
            .followers(followers)
            .avgViews(BigDecimal.valueOf(avgViews))
            .freshnessStatus(status)
            .collectedAt(collectedAt)
            .build());
  }

  private static RecommendationCandidateProjection projection(
      UUID creatorId, String platform, long followers, long avgViews) {
    return new RecommendationCandidateProjection() {
      @Override public UUID getId() { return creatorId; }
      @Override public UUID getCreatorId() { return creatorId; }
      @Override public UUID getMasterId() { return null; }
      @Override public String getPlatform() { return platform; }
      @Override public String getDisplayName() { return "PG Creator"; }
      @Override public String getUserName() { return "pg_creator"; }
      @Override public String getAvatarUrl() { return null; }
      @Override public Long getFollowers() { return followers; }
      @Override public BigDecimal getAvgViews() { return BigDecimal.valueOf(avgViews); }
      @Override public BigDecimal getAvgLikes() { return BigDecimal.ONE; }
      @Override public BigDecimal getEngagementRate() { return BigDecimal.ONE; }
      @Override public String getNiche() { return "Beauty"; }
      @Override public String getCategory() { return "Beauty"; }
      @Override public String getCreatorType() { return "KOC"; }
      @Override public Double getSemanticScore() { return 0.9; }
    };
  }
}
