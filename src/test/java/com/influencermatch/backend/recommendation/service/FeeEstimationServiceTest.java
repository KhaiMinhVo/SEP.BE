package com.influencermatch.backend.recommendation.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencermatch.backend.brand.enums.Platform;
import com.influencermatch.backend.campaign.dto.CampaignDeliverable;
import com.influencermatch.backend.campaign.model.Campaign;
import com.influencermatch.backend.collaboration.enums.CollaborationStatus;
import com.influencermatch.backend.collaboration.model.Collaboration;
import com.influencermatch.backend.collaboration.repository.CollaborationRepository;
import com.influencermatch.backend.creator.dto.RecommendationCandidateProjection;
import com.influencermatch.backend.creator.model.Creator;
import com.influencermatch.backend.creator.model.CreatorMaster;
import com.influencermatch.backend.recommendation.dto.FeeEstimateDto;
import com.influencermatch.backend.recommendation.dto.FeeEstimateSource;
import com.influencermatch.backend.recommendation.model.MarketFeeBenchmark;
import com.influencermatch.backend.recommendation.repository.MarketFeeBenchmarkRepository;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

@ExtendWith(MockitoExtension.class)
class FeeEstimationServiceTest {

  @Mock private CollaborationRepository collaborationRepository;
  @Mock private MarketFeeBenchmarkRepository marketFeeBenchmarkRepository;
  @Mock private JdbcTemplate jdbcTemplate;

  private FeeEstimationService service;
  private final ObjectMapper objectMapper = new ObjectMapper();

  @BeforeEach
  void setUp() {
    service =
        new FeeEstimationService(
            collaborationRepository, marketFeeBenchmarkRepository, objectMapper);
    service.setJdbcTemplate(jdbcTemplate);
    service.clearCohortCache();
  }

  @Test
  void rateCardMatchesNormalizedFormatAndMultipliesQuantity() {
    UUID creatorId = UUID.randomUUID();
    UUID masterId = UUID.randomUUID();
    RecommendationCandidateProjection candidate =
        candidate(creatorId, masterId, "TIKTOK", 120_000L, BigDecimal.valueOf(50_000));

    String portalJson =
        """
        {
          "rateCards": [
            {
              "id": "rc-1",
              "platform": "TIKTOK",
              "format": "SHORT_VIDEO",
              "name": "TikTok Review 60s",
              "priceVnd": 3500000,
              "turnaroundDays": 5,
              "usageRightsDays": 30,
              "deliverables": ["1 video"],
              "isPopular": true
            }
          ]
        }
        """;
    when(jdbcTemplate.queryForList(contains("creator_portal_profile"), any(Object[].class)))
        .thenReturn(List.of(Map.of("master_id", masterId, "data", portalJson)));
    when(jdbcTemplate.queryForList(contains("public_creator_metric"), any(Object[].class)))
        .thenReturn(List.of());
    when(collaborationRepository.findCompletedWithFeeForCreators(any(), any(), any()))
        .thenReturn(List.of());
    when(marketFeeBenchmarkRepository.findByIsActiveTrue()).thenReturn(List.of());

    Campaign campaign =
        Campaign.builder()
            .deliverables(List.of(new CampaignDeliverable(Platform.TIKTOK, "REELS", 2)))
            .build();

    var ctx = service.prepareBatchContext(List.of(candidate));
    FeeEstimateDto dto = service.estimate(campaign, candidate, ctx);

    assertEquals(FeeEstimateSource.RATE_CARD, dto.getSource());
    assertEquals(7_000_000L, dto.getEstimatedFeeVnd());
    assertEquals(3_500_000L, dto.getUnitFeeVnd());
    assertEquals(2, dto.getQuantity());
    assertFalse(Boolean.TRUE.equals(dto.getAssumedSingleDeliverable()));
    assertTrue(dto.getBasis().contains("TikTok Review 60s"));
  }

  @Test
  void marketBenchmarkCalibratesWithCatalogPercentileAndExcludesTargetAndBoundaries() {
    UUID targetId = UUID.randomUUID();
    RecommendationCandidateProjection target =
        candidate(targetId, null, "TIKTOK", 50_000L, BigDecimal.valueOf(75_000));

    // 10 comparable creators in [10_000, 100_000]: 7 with avgViews < 75_000, 3 with avgViews > 75_000
    // Plus 1 target creator row (must be excluded!) and 2 out-of-tier rows (9_999 and 100_001)
    List<Map<String, Object>> cohortRows = new ArrayList<>();
    cohortRows.add(cohortRow(targetId, "TIKTOK", 50_000L, 75_000));
    cohortRows.add(cohortRow(UUID.randomUUID(), "TIKTOK", 9_999L, 1_000)); // below tierMin
    cohortRows.add(cohortRow(UUID.randomUUID(), "TIKTOK", 100_001L, 999_999)); // above tierMax
    for (int i = 0; i < 7; i++) {
      long boundaryFollower = (i == 0) ? 10_000L : 40_000L + i * 1_000L;
      cohortRows.add(cohortRow(UUID.randomUUID(), "TIKTOK", boundaryFollower, 10_000 + i * 5_000));
    }
    for (int i = 0; i < 3; i++) {
      long boundaryFollower = (i == 0) ? 100_000L : 60_000L + i * 1_000L;
      cohortRows.add(cohortRow(UUID.randomUUID(), "TIKTOK", boundaryFollower, 100_000 + i * 10_000));
    }

    when(jdbcTemplate.queryForList(contains("public_creator_metric"), any(Object[].class)))
        .thenReturn(cohortRows);
    when(collaborationRepository.findCompletedWithFeeForCreators(any(), any(), any()))
        .thenReturn(List.of());
    when(marketFeeBenchmarkRepository.findByIsActiveTrue())
        .thenReturn(
            List.of(
                MarketFeeBenchmark.builder()
                    .platform("TIKTOK")
                    .contentType("VIDEO")
                    .followerMin(10_000L)
                    .followerMax(100_000L)
                    .minVnd(1_000_000L)
                    .maxVnd(3_000_000L)
                    .sourceName("TCC SME Benchmark 2026")
                    .sourceUrl("https://tcc-agency.com/benchmark")
                    .isActive(true)
                    .build()));

    Campaign campaign =
        Campaign.builder()
            .deliverables(List.of(new CampaignDeliverable(Platform.TIKTOK, "SHORT_VIDEO", 1)))
            .build();

    var ctx = service.prepareBatchContext(List.of(target));
    FeeEstimateDto dto = service.estimate(campaign, target, ctx);

    assertEquals(FeeEstimateSource.MARKET_BENCHMARK, dto.getSource());
    // 1_000_000 + (3_000_000 - 1_000_000) * 0.70 = 2_400_000
    assertEquals(2_400_000L, dto.getEstimatedFeeVnd());
    assertEquals(1_000_000L, dto.getMinFeeVnd());
    assertEquals(3_000_000L, dto.getMaxFeeVnd());
    assertTrue(dto.getBasis().contains("Non-binding market estimate"));
    assertTrue(dto.getBasis().contains("P=0.70"));
    assertTrue(dto.getBasis().contains("cohort=10"));
    assertTrue(dto.getBasis().contains("TCC SME Benchmark 2026"));

    // Cache consistency: second prepareBatchContext within TTL should reuse cached cohort (no 2nd SQL)
    var ctx2 = service.prepareBatchContext(List.of(target));
    FeeEstimateDto dto2 = service.estimate(campaign, target, ctx2);
    assertEquals(dto.getEstimatedFeeVnd(), dto2.getEstimatedFeeVnd());
    verify(jdbcTemplate, times(1)).queryForList(contains("public_creator_metric"), any(Object[].class));
  }

  @Test
  void marketBenchmarkUsesTieAwarePercentileCalculation() {
    UUID targetId = UUID.randomUUID();
    RecommendationCandidateProjection target =
        candidate(targetId, null, "TIKTOK", 50_000L, BigDecimal.valueOf(50_000));

    // 10 comparable creators: 6 strictly below, 4 tied at 50_000 -> P = (6 + 0.5 * 4) / 10 = 0.80
    List<Map<String, Object>> cohortRows = new ArrayList<>();
    for (int i = 0; i < 6; i++) {
      cohortRows.add(cohortRow(UUID.randomUUID(), "TIKTOK", 30_000L, 10_000 + i * 1_000));
    }
    for (int i = 0; i < 4; i++) {
      cohortRows.add(cohortRow(UUID.randomUUID(), "TIKTOK", 40_000L, 50_000));
    }

    when(jdbcTemplate.queryForList(contains("public_creator_metric"), any(Object[].class)))
        .thenReturn(cohortRows);
    when(collaborationRepository.findCompletedWithFeeForCreators(any(), any(), any()))
        .thenReturn(List.of());
    when(marketFeeBenchmarkRepository.findByIsActiveTrue())
        .thenReturn(
            List.of(
                MarketFeeBenchmark.builder()
                    .platform("TIKTOK")
                    .contentType("VIDEO")
                    .followerMin(10_000L)
                    .followerMax(100_000L)
                    .minVnd(1_000_000L)
                    .maxVnd(3_000_000L)
                    .sourceName("VN SME Survey")
                    .isActive(true)
                    .build()));

    Campaign campaign =
        Campaign.builder()
            .deliverables(List.of(new CampaignDeliverable(Platform.TIKTOK, "VIDEO", 1)))
            .build();

    var ctx = service.prepareBatchContext(List.of(target));
    FeeEstimateDto dto = service.estimate(campaign, target, ctx);

    // 1_000_000 + 2_000_000 * 0.80 = 2_600_000
    assertEquals(2_600_000L, dto.getEstimatedFeeVnd());
    assertTrue(dto.getBasis().contains("P=0.80"));
    assertTrue(dto.getBasis().contains("cohort=10"));
  }

  @Test
  void marketBenchmarkFallsBackToMidpointWhenCohortTooSmallOrMetricsMissingOrNonVideo() {
    UUID targetId = UUID.randomUUID();
    RecommendationCandidateProjection targetWithViews =
        candidate(targetId, null, "TIKTOK", 50_000L, BigDecimal.valueOf(80_000));
    RecommendationCandidateProjection targetMissingViews =
        candidate(UUID.randomUUID(), null, "TIKTOK", 50_000L, null);

    // 9 comparable creators + 1 target creator => only 9 excluding target (< 10)
    List<Map<String, Object>> nineOthers = new ArrayList<>();
    nineOthers.add(cohortRow(targetId, "TIKTOK", 50_000L, 80_000));
    for (int i = 0; i < 9; i++) {
      nineOthers.add(cohortRow(UUID.randomUUID(), "TIKTOK", 50_000L, 10_000 + i * 1_000));
    }

    when(jdbcTemplate.queryForList(contains("public_creator_metric"), any(Object[].class)))
        .thenReturn(nineOthers);
    when(collaborationRepository.findCompletedWithFeeForCreators(any(), any(), any()))
        .thenReturn(List.of());
    when(marketFeeBenchmarkRepository.findByIsActiveTrue())
        .thenReturn(
            List.of(
                MarketFeeBenchmark.builder()
                    .platform("TIKTOK")
                    .contentType("VIDEO")
                    .followerMin(10_000L)
                    .followerMax(100_000L)
                    .minVnd(2_000_000L)
                    .maxVnd(4_000_000L)
                    .sourceName("VN SME Survey")
                    .isActive(true)
                    .build(),
                MarketFeeBenchmark.builder()
                    .platform("TIKTOK")
                    .contentType("POST")
                    .followerMin(10_000L)
                    .followerMax(100_000L)
                    .minVnd(1_000_000L)
                    .maxVnd(2_000_000L)
                    .sourceName("VN SME Survey")
                    .isActive(true)
                    .build()));

    Campaign videoCampaign =
        Campaign.builder()
            .deliverables(List.of(new CampaignDeliverable(Platform.TIKTOK, "VIDEO", 1)))
            .build();
    Campaign postCampaign =
        Campaign.builder()
            .deliverables(List.of(new CampaignDeliverable(Platform.TIKTOK, "POST", 1)))
            .build();

    var ctx = service.prepareBatchContext(List.of(targetWithViews, targetMissingViews));

    // Insufficient cohort (< 10 excluding target) -> midpoint 3_000_000
    FeeEstimateDto smallCohortDto = service.estimate(videoCampaign, targetWithViews, ctx);
    assertEquals(FeeEstimateSource.MARKET_BENCHMARK, smallCohortDto.getSource());
    assertEquals(3_000_000L, smallCohortDto.getEstimatedFeeVnd());
    assertTrue(smallCohortDto.getBasis().contains("P=0.50"));
    assertTrue(smallCohortDto.getBasis().contains("cohort=9 < 10"));

    // Missing avgViews -> midpoint 3_000_000
    FeeEstimateDto missingViewsDto = service.estimate(videoCampaign, targetMissingViews, ctx);
    assertEquals(3_000_000L, missingViewsDto.getEstimatedFeeVnd());
    assertTrue(missingViewsDto.getBasis().contains("avgViews unavailable"));

    // Non-video deliverable (POST) -> midpoint 1_500_000
    FeeEstimateDto postDto = service.estimate(postCampaign, targetWithViews, ctx);
    assertEquals(1_500_000L, postDto.getEstimatedFeeVnd());
    assertTrue(postDto.getBasis().contains("avgViews not suitable for POST"));
  }

  @Test
  void mixedComboAndIncompatibleAndZeroRateCardsAreIgnored() {
    UUID creatorId = UUID.randomUUID();
    UUID masterId = UUID.randomUUID();
    RecommendationCandidateProjection candidate =
        candidate(creatorId, masterId, "TIKTOK", 80_000L, BigDecimal.valueOf(20_000));

    String portalJson =
        """
        {
          "rateCards": [
            {"id":"rc-combo","platform":"TIKTOK","format":"COMBO","name":"Combo","priceVnd":9000000,"turnaroundDays":7,"usageRightsDays":30},
            {"id":"rc-multi","platform":"MULTI_PLATFORM","format":"VIDEO","name":"Multi","priceVnd":8000000,"turnaroundDays":7,"usageRightsDays":30},
            {"id":"rc-zero","platform":"TIKTOK","format":"VIDEO","name":"Zero","priceVnd":0,"turnaroundDays":7,"usageRightsDays":30},
            {"id":"rc-story","platform":"TIKTOK","format":"STORY","name":"Story","priceVnd":1500000,"turnaroundDays":3,"usageRightsDays":30}
          ]
        }
        """;
    when(jdbcTemplate.queryForList(contains("creator_portal_profile"), any(Object[].class)))
        .thenReturn(List.of(Map.of("master_id", masterId, "data", portalJson)));
    when(jdbcTemplate.queryForList(contains("public_creator_metric"), any(Object[].class)))
        .thenReturn(List.of());
    when(collaborationRepository.findCompletedWithFeeForCreators(any(), any(), any()))
        .thenReturn(List.of());
    when(marketFeeBenchmarkRepository.findByIsActiveTrue()).thenReturn(List.of());

    Campaign campaign =
        Campaign.builder()
            .deliverables(List.of(new CampaignDeliverable(Platform.TIKTOK, "VIDEO", 1)))
            .build();

    var ctx = service.prepareBatchContext(List.of(candidate));
    FeeEstimateDto dto = service.estimate(campaign, candidate, ctx);

    assertEquals(FeeEstimateSource.QUOTE_REQUIRED, dto.getSource());
    assertNull(dto.getEstimatedFeeVnd());
  }

  @Test
  void historicalMedianExcludesMixedPackagesAndRequiresAtLeastThreeComparableCollaborations() {
    UUID creatorId = UUID.randomUUID();
    UUID masterId = UUID.randomUUID();
    RecommendationCandidateProjection candidate =
        candidate(creatorId, masterId, "TIKTOK", 90_000L, BigDecimal.valueOf(30_000));

    Creator creator = new Creator();
    creator.setId(creatorId);
    CreatorMaster master = new CreatorMaster();
    master.setId(masterId);

    List<Collaboration> insufficient =
        List.of(
            completedCollab(creator, master, 6_000_000, List.of(new CampaignDeliverable(Platform.TIKTOK, "VIDEO", 2))),
            completedCollab(creator, master, 4_000_000, List.of(new CampaignDeliverable(Platform.TIKTOK, "SHORT_VIDEO", 1))),
            completedCollab(
                creator,
                master,
                6_000_000,
                List.of(
                    new CampaignDeliverable(Platform.TIKTOK, "VIDEO", 1),
                    new CampaignDeliverable(Platform.TIKTOK, "STORY", 2))),
            completedCollab(creator, master, 5_000_000, List.of()));

    when(jdbcTemplate.queryForList(contains("creator_portal_profile"), any(Object[].class)))
        .thenReturn(List.of());
    when(jdbcTemplate.queryForList(contains("public_creator_metric"), any(Object[].class)))
        .thenReturn(List.of());
    when(collaborationRepository.findCompletedWithFeeForCreators(any(), any(), any()))
        .thenReturn(insufficient);
    when(marketFeeBenchmarkRepository.findByIsActiveTrue()).thenReturn(List.of());

    Campaign campaign =
        Campaign.builder()
            .deliverables(List.of(new CampaignDeliverable(Platform.TIKTOK, "VIDEO", 2)))
            .build();

    var ctxInsufficient = service.prepareBatchContext(List.of(candidate));
    assertEquals(
        FeeEstimateSource.QUOTE_REQUIRED,
        service.estimate(campaign, candidate, ctxInsufficient).getSource());

    List<Collaboration> sufficient = new ArrayList<>(insufficient);
    sufficient.add(
        completedCollab(
            creator,
            master,
            5_000_000,
            List.of(new CampaignDeliverable(Platform.TIKTOK, "REELS", 1))));
    when(collaborationRepository.findCompletedWithFeeForCreators(any(), any(), any()))
        .thenReturn(sufficient);

    var ctxSufficient = service.prepareBatchContext(List.of(candidate));
    FeeEstimateDto medianDto = service.estimate(campaign, candidate, ctxSufficient);

    assertEquals(FeeEstimateSource.HISTORICAL_MEDIAN, medianDto.getSource());
    assertEquals(8_000_000L, medianDto.getEstimatedFeeVnd());
    assertEquals(4_000_000L, medianDto.getUnitFeeVnd());
    assertEquals(6_000_000L, medianDto.getMinFeeVnd());
    assertEquals(10_000_000L, medianDto.getMaxFeeVnd());
  }

  @Test
  void verifiedV76SeededTiersPreserveExactRangesAndLeaveUnsupportedGapsAsQuoteRequired() {
    List<MarketFeeBenchmark> v76Benchmarks =
        List.of(
            MarketFeeBenchmark.builder()
                .id(UUID.randomUUID())
                .platform("TIKTOK")
                .contentType("VIDEO")
                .followerMin(40_000L)
                .followerMax(50_000L)
                .minVnd(500_000L)
                .maxVnd(1_000_000L)
                .sourceName("REVU Vietnam - Bao gia KOL TikTok 2025")
                .sourceUrl("https://blog.vn.revu.net/bao-gia-kol-tiktok/")
                .isActive(true)
                .build(),
            MarketFeeBenchmark.builder()
                .id(UUID.randomUUID())
                .platform("TIKTOK")
                .contentType("VIDEO")
                .followerMin(100_000L)
                .followerMax(300_000L)
                .minVnd(1_000_000L)
                .maxVnd(3_000_000L)
                .sourceName("REVU Vietnam - Bao gia KOL TikTok 2025")
                .sourceUrl("https://blog.vn.revu.net/bao-gia-kol-tiktok/")
                .isActive(true)
                .build());

    UUID microId = UUID.randomUUID();
    UUID gapId = UUID.randomUUID();
    UUID igId = UUID.randomUUID();

    var micro = candidate(microId, null, "TIKTOK", 45_000L, BigDecimal.valueOf(30_000));
    var gap = candidate(gapId, null, "TIKTOK", 75_000L, BigDecimal.valueOf(50_000));
    var ig = candidate(igId, null, "INSTAGRAM", 45_000L, BigDecimal.valueOf(30_000));

    when(jdbcTemplate.queryForList(contains("public_creator_metric"), any(Object[].class)))
        .thenReturn(List.of());
    when(collaborationRepository.findCompletedWithFeeForCreators(any(), any(), any()))
        .thenReturn(List.of());
    when(marketFeeBenchmarkRepository.findByIsActiveTrue()).thenReturn(v76Benchmarks);

    Campaign tiktokCampaign =
        Campaign.builder()
            .deliverables(List.of(new CampaignDeliverable(Platform.TIKTOK, "VIDEO", 1)))
            .build();
    Campaign igCampaign =
        Campaign.builder()
            .deliverables(List.of(new CampaignDeliverable(Platform.INSTAGRAM, "VIDEO", 1)))
            .build();

    var ctx = service.prepareBatchContext(List.of(micro, gap, ig));

    FeeEstimateDto microDto = service.estimate(tiktokCampaign, micro, ctx);
    assertEquals(FeeEstimateSource.MARKET_BENCHMARK, microDto.getSource());
    assertEquals(750_000L, microDto.getEstimatedFeeVnd());
    assertEquals(500_000L, microDto.getMinFeeVnd());
    assertEquals(1_000_000L, microDto.getMaxFeeVnd());
    assertEquals("SPECIFIC", microDto.getBenchmarkLevel());
    assertEquals("MEDIUM", microDto.getPricingConfidence());
    assertTrue(microDto.getBasis().contains("https://blog.vn.revu.net/bao-gia-kol-tiktok/"));

    FeeEstimateDto gapDto = service.estimate(tiktokCampaign, gap, ctx);
    assertEquals(FeeEstimateSource.QUOTE_REQUIRED, gapDto.getSource());
    assertNull(gapDto.getEstimatedFeeVnd());
    assertNull(gapDto.getPricingConfidence());

    FeeEstimateDto igDto = service.estimate(igCampaign, ig, ctx);
    assertEquals(FeeEstimateSource.QUOTE_REQUIRED, igDto.getSource());
    assertNull(igDto.getEstimatedFeeVnd());
  }

  @Test
  void generalBenchmarkAppliesLowConfidenceMidpointToCompatibleDeliverablesAndRejectsLivestream() {
    List<MarketFeeBenchmark> mixedBenchmarks =
        List.of(
            MarketFeeBenchmark.builder()
                .id(UUID.randomUUID())
                .platform("TIKTOK")
                .contentType("VIDEO")
                .followerMin(40_000L)
                .followerMax(50_000L)
                .minVnd(500_000L)
                .maxVnd(1_000_000L)
                .benchmarkLevel("SPECIFIC")
                .sourceName("REVU TikTok Specific")
                .sourceUrl("https://blog.vn.revu.net/bao-gia-kol-tiktok/")
                .isActive(true)
                .build(),
            MarketFeeBenchmark.builder()
                .id(UUID.randomUUID())
                .platform("ALL")
                .contentType("GENERAL_SINGLE_CONTENT")
                .followerMin(10_001L)
                .followerMax(50_000L)
                .minVnd(5_000_000L)
                .maxVnd(10_000_000L)
                .benchmarkLevel("GENERAL")
                .sourceName("REVU General KOL 2025")
                .sourceUrl("https://blog.vn.revu.net/gia-book-kol/")
                .isActive(true)
                .build());

    var tiktokMicro = candidate(UUID.randomUUID(), null, "TIKTOK", 45_000L, BigDecimal.valueOf(30_000));
    var igMicro = candidate(UUID.randomUUID(), null, "INSTAGRAM", 25_000L, BigDecimal.valueOf(15_000));

    when(jdbcTemplate.queryForList(contains("public_creator_metric"), any(Object[].class)))
        .thenReturn(List.of());
    when(collaborationRepository.findCompletedWithFeeForCreators(any(), any(), any()))
        .thenReturn(List.of());
    when(marketFeeBenchmarkRepository.findByIsActiveTrue()).thenReturn(mixedBenchmarks);

    Campaign tiktokVideo =
        Campaign.builder()
            .deliverables(List.of(new CampaignDeliverable(Platform.TIKTOK, "VIDEO", 1)))
            .build();
    Campaign igPost =
        Campaign.builder()
            .deliverables(List.of(new CampaignDeliverable(Platform.INSTAGRAM, "POST", 1)))
            .build();
    Campaign igLivestream =
        Campaign.builder()
            .deliverables(List.of(new CampaignDeliverable(Platform.INSTAGRAM, "LIVESTREAM", 1)))
            .build();

    var ctx = service.prepareBatchContext(List.of(tiktokMicro, igMicro));

    // SPECIFIC takes precedence over GENERAL for TIKTOK + VIDEO at 45k
    FeeEstimateDto specificDto = service.estimate(tiktokVideo, tiktokMicro, ctx);
    assertEquals("SPECIFIC", specificDto.getBenchmarkLevel());
    assertEquals("MEDIUM", specificDto.getPricingConfidence());
    assertEquals(750_000L, specificDto.getEstimatedFeeVnd());

    // GENERAL applies to INSTAGRAM + POST at 25k with LOW confidence midpoint
    FeeEstimateDto generalDto = service.estimate(igPost, igMicro, ctx);
    assertEquals(FeeEstimateSource.MARKET_BENCHMARK, generalDto.getSource());
    assertEquals("GENERAL", generalDto.getBenchmarkLevel());
    assertEquals("LOW", generalDto.getPricingConfidence());
    assertEquals(7_500_000L, generalDto.getEstimatedFeeVnd());
    assertEquals(5_000_000L, generalDto.getMinFeeVnd());
    assertEquals(10_000_000L, generalDto.getMaxFeeVnd());
    assertTrue(generalDto.getBasis().contains("LOW pricing confidence"));
    assertTrue(generalDto.getBasis().contains("not INSTAGRAM-specific"));

    // GENERAL must NOT apply to LIVESTREAM -> QUOTE_REQUIRED
    FeeEstimateDto livestreamDto = service.estimate(igLivestream, igMicro, ctx);
    assertEquals(FeeEstimateSource.QUOTE_REQUIRED, livestreamDto.getSource());
    assertNull(livestreamDto.getEstimatedFeeVnd());
  }

  @Test
  void followerBoundariesSwitchCleanlyBetweenSpecificAndGeneralWithoutArtificialSmoothing() {
    List<MarketFeeBenchmark> benchmarks =
        List.of(
            MarketFeeBenchmark.builder()
                .id(UUID.randomUUID())
                .platform("TIKTOK")
                .contentType("VIDEO")
                .followerMin(40_000L)
                .followerMax(50_000L)
                .minVnd(500_000L)
                .maxVnd(1_000_000L)
                .benchmarkLevel("SPECIFIC")
                .sourceName("REVU TikTok Specific")
                .sourceUrl("https://blog.vn.revu.net/bao-gia-kol-tiktok/")
                .isActive(true)
                .build(),
            MarketFeeBenchmark.builder()
                .id(UUID.randomUUID())
                .platform("TIKTOK")
                .contentType("VIDEO")
                .followerMin(100_000L)
                .followerMax(300_000L)
                .minVnd(1_000_000L)
                .maxVnd(3_000_000L)
                .benchmarkLevel("SPECIFIC")
                .sourceName("REVU TikTok Specific")
                .sourceUrl("https://blog.vn.revu.net/bao-gia-kol-tiktok/")
                .isActive(true)
                .build(),
            MarketFeeBenchmark.builder()
                .id(UUID.randomUUID())
                .platform("ALL")
                .contentType("GENERAL_SINGLE_CONTENT")
                .followerMin(10_001L)
                .followerMax(50_000L)
                .minVnd(5_000_000L)
                .maxVnd(10_000_000L)
                .benchmarkLevel("GENERAL")
                .sourceName("REVU General KOL 2025")
                .sourceUrl("https://blog.vn.revu.net/gia-book-kol/")
                .isActive(true)
                .build(),
            MarketFeeBenchmark.builder()
                .id(UUID.randomUUID())
                .platform("ALL")
                .contentType("GENERAL_SINGLE_CONTENT")
                .followerMin(50_001L)
                .followerMax(100_000L)
                .minVnd(10_000_000L)
                .maxVnd(20_000_000L)
                .benchmarkLevel("GENERAL")
                .sourceName("REVU General KOL 2025")
                .sourceUrl("https://blog.vn.revu.net/gia-book-kol/")
                .isActive(true)
                .build(),
            MarketFeeBenchmark.builder()
                .id(UUID.randomUUID())
                .platform("ALL")
                .contentType("GENERAL_SINGLE_CONTENT")
                .followerMin(100_001L)
                .followerMax(500_000L)
                .minVnd(20_000_000L)
                .maxVnd(50_000_000L)
                .benchmarkLevel("GENERAL")
                .sourceName("REVU General KOL 2025")
                .sourceUrl("https://blog.vn.revu.net/gia-book-kol/")
                .isActive(true)
                .build());

    when(jdbcTemplate.queryForList(contains("public_creator_metric"), any(Object[].class)))
        .thenReturn(List.of());
    when(collaborationRepository.findCompletedWithFeeForCreators(any(), any(), any()))
        .thenReturn(List.of());
    when(marketFeeBenchmarkRepository.findByIsActiveTrue()).thenReturn(benchmarks);

    Campaign tiktokVideo =
        Campaign.builder()
            .deliverables(List.of(new CampaignDeliverable(Platform.TIKTOK, "VIDEO", 1)))
            .build();

    long[] boundaryFollowers = {
      39_999L, 40_000L, 50_000L, 50_001L, 99_999L, 100_000L, 300_000L, 300_001L
    };
    List<RecommendationCandidateProjection> candidates = new ArrayList<>();
    for (long f : boundaryFollowers) {
      candidates.add(candidate(UUID.randomUUID(), null, "TIKTOK", f, BigDecimal.valueOf(20_000)));
    }
    var ctx = service.prepareBatchContext(candidates);

    // 39,999 -> GENERAL (10,001-50,000 midpoint 7.5M); 40,000 -> SPECIFIC (40k-50k midpoint 750k)
    assertEquals("GENERAL", service.estimate(tiktokVideo, candidates.get(0), ctx).getBenchmarkLevel());
    assertEquals(7_500_000L, service.estimate(tiktokVideo, candidates.get(0), ctx).getEstimatedFeeVnd());
    assertEquals("SPECIFIC", service.estimate(tiktokVideo, candidates.get(1), ctx).getBenchmarkLevel());
    assertEquals(750_000L, service.estimate(tiktokVideo, candidates.get(1), ctx).getEstimatedFeeVnd());

    // 50,000 -> SPECIFIC (750k); 50,001 -> GENERAL (50,001-100,000 midpoint 15M)
    assertEquals("SPECIFIC", service.estimate(tiktokVideo, candidates.get(2), ctx).getBenchmarkLevel());
    assertEquals(750_000L, service.estimate(tiktokVideo, candidates.get(2), ctx).getEstimatedFeeVnd());
    assertEquals("GENERAL", service.estimate(tiktokVideo, candidates.get(3), ctx).getBenchmarkLevel());
    assertEquals(15_000_000L, service.estimate(tiktokVideo, candidates.get(3), ctx).getEstimatedFeeVnd());

    // 99,999 -> GENERAL (15M); 100,000 -> SPECIFIC (100k-300k midpoint 2M)
    assertEquals("GENERAL", service.estimate(tiktokVideo, candidates.get(4), ctx).getBenchmarkLevel());
    assertEquals(15_000_000L, service.estimate(tiktokVideo, candidates.get(4), ctx).getEstimatedFeeVnd());
    assertEquals("SPECIFIC", service.estimate(tiktokVideo, candidates.get(5), ctx).getBenchmarkLevel());
    assertEquals(2_000_000L, service.estimate(tiktokVideo, candidates.get(5), ctx).getEstimatedFeeVnd());

    // 300,000 -> SPECIFIC (2M); 300,001 -> GENERAL (100,001-500,000 midpoint 35M)
    assertEquals("SPECIFIC", service.estimate(tiktokVideo, candidates.get(6), ctx).getBenchmarkLevel());
    assertEquals(2_000_000L, service.estimate(tiktokVideo, candidates.get(6), ctx).getEstimatedFeeVnd());
    assertEquals("GENERAL", service.estimate(tiktokVideo, candidates.get(7), ctx).getBenchmarkLevel());
    assertEquals(35_000_000L, service.estimate(tiktokVideo, candidates.get(7), ctx).getEstimatedFeeVnd());
  }

  private static Map<String, Object> cohortRow(
      UUID creatorId, String platform, long followers, long avgViews) {
    Map<String, Object> row = new HashMap<>();
    row.put("creator_id", creatorId);
    row.put("platform", platform);
    row.put("followers", followers);
    row.put("avg_views", BigDecimal.valueOf(avgViews));
    return row;
  }

  private static Collaboration completedCollab(
      Creator creator, CreatorMaster master, long feeVnd, List<CampaignDeliverable> deliverables) {
    Campaign c = Campaign.builder().deliverables(deliverables).build();
    return Collaboration.builder()
        .id(UUID.randomUUID())
        .creator(creator)
        .master(master)
        .campaign(c)
        .agreedFee(BigDecimal.valueOf(feeVnd))
        .currency("VND")
        .status(CollaborationStatus.COMPLETED)
        .build();
  }

  private static RecommendationCandidateProjection candidate(
      UUID creatorId, UUID masterId, String platform, Long followers, BigDecimal avgViews) {
    return new RecommendationCandidateProjection() {
      @Override public UUID getId() { return creatorId; }
      @Override public UUID getCreatorId() { return creatorId; }
      @Override public UUID getMasterId() { return masterId; }
      @Override public String getPlatform() { return platform; }
      @Override public String getDisplayName() { return "Creator"; }
      @Override public String getUserName() { return "creator"; }
      @Override public String getAvatarUrl() { return null; }
      @Override public Long getFollowers() { return followers; }
      @Override public BigDecimal getAvgViews() { return avgViews; }
      @Override public BigDecimal getAvgLikes() { return BigDecimal.ONE; }
      @Override public BigDecimal getEngagementRate() { return BigDecimal.ONE; }
      @Override public String getNiche() { return "Beauty"; }
      @Override public String getCategory() { return "Beauty"; }
      @Override public String getCreatorType() { return "KOC"; }
      @Override public Double getSemanticScore() { return 0.9; }
    };
  }
}
