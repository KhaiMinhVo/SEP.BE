package com.influencermatch.backend.recommendation.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencermatch.backend.campaign.dto.CampaignDeliverable;
import com.influencermatch.backend.campaign.model.Campaign;
import com.influencermatch.backend.collaboration.enums.CollaborationStatus;
import com.influencermatch.backend.collaboration.model.Collaboration;
import com.influencermatch.backend.collaboration.repository.CollaborationRepository;
import com.influencermatch.backend.creator.dto.RecommendationCandidateProjection;
import com.influencermatch.backend.creator.portal.PortalDtos.RateCardItem;
import com.influencermatch.backend.recommendation.dto.FeeEstimateDto;
import com.influencermatch.backend.recommendation.dto.FeeEstimateSource;
import com.influencermatch.backend.recommendation.model.MarketFeeBenchmark;
import com.influencermatch.backend.recommendation.repository.MarketFeeBenchmarkRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class FeeEstimationService {

  static final int MIN_HISTORICAL_SAMPLES = 3;
  static final int MIN_BENCHMARK_COHORT_SIZE = 10;
  static final int METRIC_RECENCY_DAYS = 90;
  static final Duration COHORT_CACHE_TTL = Duration.ofMinutes(5);

  private final CollaborationRepository collaborationRepository;
  private final MarketFeeBenchmarkRepository marketFeeBenchmarkRepository;
  private final ObjectMapper objectMapper;

  @Autowired(required = false)
  private JdbcTemplate jdbcTemplate;

  private final Map<String, CachedPlatformCohort> cohortCache = new ConcurrentHashMap<>();

  public void setJdbcTemplate(JdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  public void clearCohortCache() {
    cohortCache.clear();
  }

  public BatchPricingContext prepareBatchContext(
      List<? extends RecommendationCandidateProjection> candidates) {
    if (candidates == null || candidates.isEmpty()) {
      return BatchPricingContext.empty();
    }

    Set<UUID> creatorIds = new LinkedHashSet<>();
    Set<UUID> masterIds = new LinkedHashSet<>();
    Set<String> platforms = new LinkedHashSet<>();
    for (RecommendationCandidateProjection c : candidates) {
      if (c.getCreatorId() != null) {
        creatorIds.add(c.getCreatorId());
      }
      if (c.getMasterId() != null) {
        masterIds.add(c.getMasterId());
      }
      if (c.getPlatform() != null && !c.getPlatform().isBlank()) {
        platforms.add(c.getPlatform().trim().toUpperCase(Locale.ROOT));
      }
    }

    Map<UUID, List<RateCardItem>> rateCardsByMasterId = loadRateCardsBatch(masterIds);
    Map<UUID, List<Collaboration>> collabsByCreatorOrMaster =
        loadCompletedCollaborationsBatch(creatorIds, masterIds);
    List<MarketFeeBenchmark> activeBenchmarks =
        Optional.ofNullable(marketFeeBenchmarkRepository.findByIsActiveTrue()).orElse(List.of());
    Map<String, List<CatalogCohortMember>> catalogCohortByPlatform =
        loadCatalogCohortBatch(platforms);

    return new BatchPricingContext(
        rateCardsByMasterId, collabsByCreatorOrMaster, activeBenchmarks, catalogCohortByPlatform);
  }

  public FeeEstimateDto estimate(
      Campaign campaign,
      RecommendationCandidateProjection candidate,
      BatchPricingContext context) {
    if (campaign == null || candidate == null || candidate.getPlatform() == null) {
      return quoteRequired("Insufficient campaign or creator platform metadata", false, 0, null);
    }

    String targetPlatform = candidate.getPlatform().trim().toUpperCase(Locale.ROOT);
    List<DeliverableTarget> targets = resolveDeliverableTargets(campaign, targetPlatform);
    if (targets.isEmpty()) {
      return quoteRequired(
          "No matching deliverables for creator platform " + targetPlatform, false, 0, null);
    }

    boolean assumedSingle = targets.size() == 1 && targets.getFirst().assumed();
    int totalQty = targets.stream().mapToInt(DeliverableTarget::quantity).sum();
    String summary = buildDeliverableSummary(targets);

    boolean isClaimed = candidate.getMasterId() != null;
    List<RateCardItem> rateCards =
        isClaimed
            ? context.rateCardsByMasterId().getOrDefault(candidate.getMasterId(), List.of())
            : List.of();
    List<Collaboration> completedCollabs = collectCandidateCollaborations(candidate, context);
    List<CatalogCohortMember> platformCohort =
        context.catalogCohortByPlatform().getOrDefault(targetPlatform, List.of());

    List<ResolvedDeliverableFee> resolved = new ArrayList<>();
    for (DeliverableTarget target : targets) {
      ResolvedDeliverableFee part =
          resolveSingleDeliverable(
              target,
              targetPlatform,
              candidate,
              isClaimed,
              rateCards,
              completedCollabs,
              context.activeBenchmarks(),
              platformCohort);
      if (part == null) {
        return quoteRequired(
            "Quote required: no rate card, >=3 comparable collaborations, or market benchmark for "
                + targetPlatform
                + " "
                + target.normalizedContentType(),
            assumedSingle,
            totalQty,
            summary);
      }
      resolved.add(part);
    }

    long totalEstimated = resolved.stream().mapToLong(ResolvedDeliverableFee::totalVnd).sum();
    boolean hasRange =
        resolved.stream().anyMatch(r -> r.minTotalVnd() != null && r.maxTotalVnd() != null);
    Long totalMin =
        hasRange
            ? resolved.stream()
                .mapToLong(r -> r.minTotalVnd() != null ? r.minTotalVnd() : r.totalVnd())
                .sum()
            : null;
    Long totalMax =
        hasRange
            ? resolved.stream()
                .mapToLong(r -> r.maxTotalVnd() != null ? r.maxTotalVnd() : r.totalVnd())
                .sum()
            : null;

    FeeEstimateSource overallSource =
        resolved.stream()
            .map(ResolvedDeliverableFee::source)
            .max(Comparator.comparingInt(Enum::ordinal))
            .orElse(FeeEstimateSource.QUOTE_REQUIRED);

    Long unitFee =
        resolved.size() == 1
            ? resolved.getFirst().unitVnd()
            : (totalQty > 0 ? totalEstimated / totalQty : null);

    String basis = buildBasis(resolved, assumedSingle);
    String benchmarkLevel =
        resolved.stream()
            .map(ResolvedDeliverableFee::benchmarkLevel)
            .filter(Objects::nonNull)
            .max(Comparator.comparingInt(lvl -> "GENERAL".equals(lvl) ? 2 : 1))
            .orElse(null);
    String pricingConfidence =
        resolved.stream()
            .map(ResolvedDeliverableFee::pricingConfidence)
            .filter(Objects::nonNull)
            .max(Comparator.comparingInt(conf -> switch (conf) {
              case "LOW" -> 3;
              case "MEDIUM" -> 2;
              default -> 1;
            }))
            .orElse(null);

    return FeeEstimateDto.builder()
        .source(overallSource)
        .estimatedFeeVnd(totalEstimated)
        .minFeeVnd(totalMin)
        .maxFeeVnd(totalMax)
        .unitFeeVnd(unitFee)
        .quantity(totalQty)
        .deliverableSummary(summary)
        .assumedSingleDeliverable(assumedSingle)
        .benchmarkLevel(benchmarkLevel)
        .pricingConfidence(pricingConfidence)
        .basis(basis)
        .build();
  }

  private ResolvedDeliverableFee resolveSingleDeliverable(
      DeliverableTarget target,
      String targetPlatform,
      RecommendationCandidateProjection candidate,
      boolean isClaimed,
      List<RateCardItem> rateCards,
      List<Collaboration> completedCollabs,
      List<MarketFeeBenchmark> benchmarks,
      List<CatalogCohortMember> platformCohort) {

    // Priority 01: RATE_CARD (only for claimed creators, non-mixed packages, priceVnd > 0)
    if (isClaimed && !rateCards.isEmpty()) {
      Optional<RateCardItem> matched =
          rateCards.stream()
              .filter(rc -> rc != null && rc.priceVnd() > 0)
              .filter(rc -> !isMixedRateCard(rc))
              .filter(rc -> targetPlatform.equalsIgnoreCase(safeTrim(rc.platform())))
              .filter(
                  rc -> target.normalizedContentType().equals(normalizeContentType(rc.format())))
              .min(Comparator.comparingLong(RateCardItem::priceVnd));

      if (matched.isPresent()) {
        RateCardItem rc = matched.get();
        long unit = rc.priceVnd();
        long total = unit * target.quantity();
        return new ResolvedDeliverableFee(
            FeeEstimateSource.RATE_CARD,
            unit,
            total,
            null,
            null,
            null,
            "HIGH",
            "Rate Card: " + rc.name() + " (" + rc.format() + ")");
      }
    }

    // Priority 02: HISTORICAL_MEDIAN (>= 3 comparable completed collaborations, non-mixed)
    List<Long> comparableUnitPrices =
        extractComparableUnitPrices(
            completedCollabs, targetPlatform, target.normalizedContentType());
    if (comparableUnitPrices.size() >= MIN_HISTORICAL_SAMPLES) {
      Collections.sort(comparableUnitPrices);
      long medianUnit = computeMedian(comparableUnitPrices);
      long minUnit = comparableUnitPrices.getFirst();
      long maxUnit = comparableUnitPrices.getLast();
      return new ResolvedDeliverableFee(
          FeeEstimateSource.HISTORICAL_MEDIAN,
          medianUnit,
          medianUnit * target.quantity(),
          minUnit * target.quantity(),
          maxUnit * target.quantity(),
          null,
          "MEDIUM",
          "Historical median of "
              + comparableUnitPrices.size()
              + " comparable completed collaborations");
    }

    // Priority 03a: SPECIFIC MARKET_BENCHMARK (exact platform + contentType + follower tier)
    Long followers = candidate.getFollowers();
    if (followers != null && followers >= 0 && benchmarks != null && !benchmarks.isEmpty()) {
      Optional<MarketFeeBenchmark> specificBenchmark =
          benchmarks.stream()
              .filter(b -> Boolean.TRUE.equals(b.getIsActive()))
              .filter(b -> !"GENERAL".equalsIgnoreCase(safeTrim(b.getBenchmarkLevel())))
              .filter(b -> targetPlatform.equalsIgnoreCase(safeTrim(b.getPlatform())))
              .filter(
                  b ->
                      target
                          .normalizedContentType()
                          .equals(normalizeContentType(b.getContentType())))
              .filter(
                  b ->
                      b.getFollowerMin() != null
                          && followers >= b.getFollowerMin()
                          && (b.getFollowerMax() == null || followers <= b.getFollowerMax()))
              .filter(
                  b ->
                      b.getMinVnd() != null
                          && b.getMaxVnd() != null
                          && b.getMinVnd() > 0
                          && b.getMaxVnd() >= b.getMinVnd())
              .min(benchmarkDeterminismComparator());

      if (specificBenchmark.isPresent()) {
        MarketFeeBenchmark bm = specificBenchmark.get();
        BenchmarkCalibration calibration =
            calibrateMarketBenchmark(bm, target.normalizedContentType(), candidate, platformCohort);
        long minVnd = bm.getMinVnd();
        long maxVnd = bm.getMaxVnd();
        long calibratedUnit =
            Math.round(minVnd + (maxVnd - minVnd) * calibration.percentile());
        return new ResolvedDeliverableFee(
            FeeEstimateSource.MARKET_BENCHMARK,
            calibratedUnit,
            calibratedUnit * target.quantity(),
            minVnd * target.quantity(),
            maxVnd * target.quantity(),
            "SPECIFIC",
            "MEDIUM",
            calibration.basis());
      }

      // Priority 03b: GENERAL MARKET_BENCHMARK (cross-platform follower-tier reference, LOW confidence,
      // compatible single content only — never applied to LIVESTREAM, COMBO, or complex production)
      if (isGeneralCompatibleDeliverable(target.normalizedContentType())) {
        Optional<MarketFeeBenchmark> generalBenchmark =
            benchmarks.stream()
                .filter(b -> Boolean.TRUE.equals(b.getIsActive()))
                .filter(b -> "GENERAL".equalsIgnoreCase(safeTrim(b.getBenchmarkLevel())))
                .filter(
                    b ->
                        "ALL".equalsIgnoreCase(safeTrim(b.getPlatform()))
                            || targetPlatform.equalsIgnoreCase(safeTrim(b.getPlatform())))
                .filter(
                    b ->
                        b.getFollowerMin() != null
                            && followers >= b.getFollowerMin()
                            && (b.getFollowerMax() == null || followers <= b.getFollowerMax()))
                .filter(
                    b ->
                        b.getMinVnd() != null
                            && b.getMaxVnd() != null
                            && b.getMinVnd() > 0
                            && b.getMaxVnd() >= b.getMinVnd())
                .min(benchmarkDeterminismComparator());

        if (generalBenchmark.isPresent()) {
          MarketFeeBenchmark bm = generalBenchmark.get();
          long minVnd = bm.getMinVnd();
          long maxVnd = bm.getMaxVnd();
          long midpointUnit = Math.round(minVnd + (maxVnd - minVnd) * 0.5d);
          String sourceLabel =
              bm.getSourceUrl() != null && !bm.getSourceUrl().isBlank()
                  ? bm.getSourceName() + " (" + bm.getSourceUrl() + ")"
                  : bm.getSourceName();
          String basis =
              String.format(
                  Locale.ROOT,
                  "Non-binding GENERAL cross-platform reference (LOW pricing confidence; not %s-specific, excludes livestream/ads/production) from %s | P=0.50 (midpoint)",
                  targetPlatform,
                  sourceLabel);
          return new ResolvedDeliverableFee(
              FeeEstimateSource.MARKET_BENCHMARK,
              midpointUnit,
              midpointUnit * target.quantity(),
              minVnd * target.quantity(),
              maxVnd * target.quantity(),
              "GENERAL",
              "LOW",
              basis);
        }
      }
    }

    // Priority 04: QUOTE_REQUIRED
    return null;
  }

  private BenchmarkCalibration calibrateMarketBenchmark(
      MarketFeeBenchmark bm,
      String normalizedContentType,
      RecommendationCandidateProjection candidate,
      List<CatalogCohortMember> platformCohort) {
    String sourceLabel =
        bm.getSourceUrl() != null && !bm.getSourceUrl().isBlank()
            ? bm.getSourceName() + " (" + bm.getSourceUrl() + ")"
            : bm.getSourceName();

    if (!isVideoDeliverable(normalizedContentType)) {
      return new BenchmarkCalibration(
          0.5d,
          String.format(
              Locale.ROOT,
              "Non-binding market estimate from %s | P=0.50 (midpoint fallback: avgViews not suitable for %s, cohort=0)",
              sourceLabel,
              normalizedContentType));
    }

    BigDecimal candidateViews = candidate.getAvgViews();
    if (candidateViews == null || candidateViews.compareTo(BigDecimal.ZERO) <= 0) {
      return new BenchmarkCalibration(
          0.5d,
          String.format(
              Locale.ROOT,
              "Non-binding market estimate from %s | P=0.50 (midpoint fallback: avgViews unavailable, cohort=0)",
              sourceLabel));
    }

    UUID targetCreatorId = candidate.getCreatorId();
    long tierMin = bm.getFollowerMin() != null ? bm.getFollowerMin() : 0L;
    Long tierMax = bm.getFollowerMax();

    List<BigDecimal> comparableViews = new ArrayList<>();
    for (CatalogCohortMember member : platformCohort) {
      if (member == null || member.creatorId() == null) {
        continue;
      }
      if (targetCreatorId != null && targetCreatorId.equals(member.creatorId())) {
        continue; // Exclude target creator from cohort
      }
      if (member.followers() < tierMin || (tierMax != null && member.followers() > tierMax)) {
        continue;
      }
      if (member.avgViews() == null || member.avgViews().compareTo(BigDecimal.ZERO) <= 0) {
        continue;
      }
      comparableViews.add(member.avgViews());
    }

    int cohortSize = comparableViews.size();
    if (cohortSize < MIN_BENCHMARK_COHORT_SIZE) {
      return new BenchmarkCalibration(
          0.5d,
          String.format(
              Locale.ROOT,
              "Non-binding market estimate from %s | P=0.50 (midpoint fallback: cohort=%d < %d)",
              sourceLabel,
              cohortSize,
              MIN_BENCHMARK_COHORT_SIZE));
    }

    double percentile = computeTieAwarePercentile(candidateViews, comparableViews);
    return new BenchmarkCalibration(
        percentile,
        String.format(
            Locale.ROOT,
            "Non-binding market estimate from %s | P=%.2f (tie-aware avgViews percentile, cohort=%d, formula: min + (max - min) * P)",
            sourceLabel,
            percentile,
            cohortSize));
  }

  static double computeTieAwarePercentile(
      BigDecimal targetValue, List<BigDecimal> cohortValues) {
    if (cohortValues == null || cohortValues.isEmpty() || targetValue == null) {
      return 0.5d;
    }
    int below = 0;
    int equal = 0;
    for (BigDecimal v : cohortValues) {
      int cmp = v.compareTo(targetValue);
      if (cmp < 0) {
        below++;
      } else if (cmp == 0) {
        equal++;
      }
    }
    double p = (below + 0.5d * equal) / cohortValues.size();
    return Math.max(0.0d, Math.min(1.0d, p));
  }

  static boolean isVideoDeliverable(String normalizedContentType) {
    return "VIDEO".equals(normalizedContentType) || "LONG_VIDEO".equals(normalizedContentType);
  }

  private List<Long> extractComparableUnitPrices(
      List<Collaboration> completedCollabs, String targetPlatform, String targetContentType) {
    List<Long> unitPrices = new ArrayList<>();
    for (Collaboration collab : completedCollabs) {
      if (collab == null
          || collab.getStatus() != CollaborationStatus.COMPLETED
          || collab.getAgreedFee() == null
          || collab.getAgreedFee().compareTo(BigDecimal.ZERO) <= 0) {
        continue;
      }
      if (collab.getCurrency() != null
          && !collab.getCurrency().isBlank()
          && !"VND".equalsIgnoreCase(collab.getCurrency().trim())) {
        continue;
      }
      Campaign collabCampaign = collab.getCampaign();
      if (collabCampaign == null
          || collabCampaign.getDeliverables() == null
          || collabCampaign.getDeliverables().isEmpty()) {
        continue;
      }

      List<CampaignDeliverable> deliverables = collabCampaign.getDeliverables();
      boolean allComparable = true;
      int totalUnits = 0;
      for (CampaignDeliverable d : deliverables) {
        if (d == null
            || d.platform() == null
            || d.quantity() == null
            || d.quantity() <= 0
            || !targetPlatform.equalsIgnoreCase(d.platform().name())) {
          allComparable = false;
          break;
        }
        String normalized = normalizeContentType(d.contentType());
        if ("COMBO".equals(normalized) || !targetContentType.equals(normalized)) {
          allComparable = false;
          break;
        }
        totalUnits += d.quantity();
      }
      if (!allComparable || totalUnits <= 0) {
        continue;
      }
      long unitPrice =
          collab
              .getAgreedFee()
              .divide(BigDecimal.valueOf(totalUnits), 0, RoundingMode.HALF_UP)
              .longValue();
      if (unitPrice > 0) {
        unitPrices.add(unitPrice);
      }
    }
    return unitPrices;
  }

  private List<DeliverableTarget> resolveDeliverableTargets(
      Campaign campaign, String targetPlatform) {
    List<CampaignDeliverable> deliverables = campaign.getDeliverables();
    if (deliverables != null && !deliverables.isEmpty()) {
      Map<String, Integer> aggregatedByType = new LinkedHashMap<>();
      for (CampaignDeliverable d : deliverables) {
        if (d == null || d.platform() == null || d.quantity() == null || d.quantity() <= 0) {
          continue;
        }
        if (!targetPlatform.equalsIgnoreCase(d.platform().name())) {
          continue;
        }
        String normalized = normalizeContentType(d.contentType());
        if (normalized == null || "COMBO".equals(normalized)) {
          return List.of();
        }
        aggregatedByType.merge(normalized, d.quantity(), Integer::sum);
      }
      List<DeliverableTarget> targets = new ArrayList<>();
      for (Map.Entry<String, Integer> e : aggregatedByType.entrySet()) {
        targets.add(new DeliverableTarget(e.getKey(), e.getValue(), false));
      }
      return targets;
    }

    String fallbackType = normalizeContentType(campaign.getContentType());
    if (fallbackType == null || "COMBO".equals(fallbackType)) {
      return List.of();
    }
    if (campaign.getPlatforms() != null
        && !campaign.getPlatforms().isEmpty()
        && campaign.getPlatforms().stream()
            .noneMatch(p -> targetPlatform.equalsIgnoreCase(safeTrim(p)))) {
      return List.of();
    }
    return List.of(new DeliverableTarget(fallbackType, 1, true));
  }

  private static boolean isMixedRateCard(RateCardItem rc) {
    String p = safeTrim(rc.platform());
    String f = safeTrim(rc.format());
    return "MULTI_PLATFORM".equalsIgnoreCase(p)
        || "COMBO".equalsIgnoreCase(f)
        || "COMBO".equals(normalizeContentType(f));
  }

  public static String normalizeContentType(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    String token =
        raw.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
    return switch (token) {
      case "VIDEO",
          "SHORT_VIDEO",
          "TIKTOK_VIDEO",
          "REEL",
          "REELS",
          "IG_REEL",
          "IG_REELS",
          "SHORT",
          "SHORTS",
          "YOUTUBE_SHORTS",
          "REVIEW_VIDEO",
          "UNBOXING_VIDEO",
          "VIDEO_REVIEW" -> "VIDEO";
      case "LONG_VIDEO", "YOUTUBE_VIDEO", "DEDICATED_VIDEO", "INTEGRATION" -> "LONG_VIDEO";
      case "POST", "IMAGE", "PHOTO", "PHOTO_POST", "CAROUSEL", "IG_POST", "STATIC_POST" -> "POST";
      case "STORY", "STORIES", "IG_STORY", "TIKTOK_STORY" -> "STORY";
      case "LIVESTREAM", "LIVE", "LIVE_STREAM", "TIKTOK_LIVE" -> "LIVESTREAM";
      case "COMBO", "PACKAGE", "BUNDLE", "MIXED", "MULTI" -> "COMBO";
      default -> token;
    };
  }

  private static long computeMedian(List<Long> sorted) {
    int n = sorted.size();
    if (n % 2 == 1) {
      return sorted.get(n / 2);
    }
    return (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2L;
  }

  private Map<UUID, List<RateCardItem>> loadRateCardsBatch(Set<UUID> masterIds) {
    if (jdbcTemplate == null || masterIds.isEmpty()) {
      return Map.of();
    }
    String placeholders = String.join(",", Collections.nCopies(masterIds.size(), "?"));
    String sql =
        "select master_id, data from creator_portal_profile where master_id in ("
            + placeholders
            + ")";
    List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, masterIds.toArray());
    Map<UUID, List<RateCardItem>> result = new HashMap<>();
    for (Map<String, Object> row : rows) {
      UUID masterId = (UUID) row.get("master_id");
      Object dataObj = row.get("data");
      if (masterId == null || dataObj == null) {
        continue;
      }
      try {
        JsonNode root = objectMapper.readTree(dataObj.toString());
        JsonNode rcNode = root.path("rateCards");
        if (!rcNode.isArray() || rcNode.isEmpty()) {
          continue;
        }
        List<RateCardItem> items = new ArrayList<>();
        for (JsonNode item : rcNode) {
          items.add(objectMapper.treeToValue(item, RateCardItem.class));
        }
        result.put(masterId, items);
      } catch (Exception e) {
        log.warn("Failed to parse rateCards for masterId={}: {}", masterId, e.getMessage());
      }
    }
    return result;
  }

  private Map<UUID, List<Collaboration>> loadCompletedCollaborationsBatch(
      Set<UUID> creatorIds, Set<UUID> masterIds) {
    if (creatorIds.isEmpty() && masterIds.isEmpty()) {
      return Map.of();
    }
    Collection<UUID> effectiveCreatorIds =
        creatorIds.isEmpty() ? List.of(UUID.randomUUID()) : creatorIds;
    Collection<UUID> effectiveMasterIds =
        masterIds.isEmpty() ? List.of(UUID.randomUUID()) : masterIds;

    List<Collaboration> rows =
        Optional.ofNullable(
                collaborationRepository.findCompletedWithFeeForCreators(
                    CollaborationStatus.COMPLETED, effectiveCreatorIds, effectiveMasterIds))
            .orElse(List.of());

    Map<UUID, List<Collaboration>> grouped = new HashMap<>();
    for (Collaboration c : rows) {
      if (c.getCreator() != null && c.getCreator().getId() != null) {
        grouped.computeIfAbsent(c.getCreator().getId(), k -> new ArrayList<>()).add(c);
      }
      if (c.getMaster() != null && c.getMaster().getId() != null) {
        grouped.computeIfAbsent(c.getMaster().getId(), k -> new ArrayList<>()).add(c);
      } else if (c.getCreator() != null
          && c.getCreator().getMaster() != null
          && c.getCreator().getMaster().getId() != null) {
        grouped
            .computeIfAbsent(c.getCreator().getMaster().getId(), k -> new ArrayList<>())
            .add(c);
      }
    }
    return grouped;
  }

  private Map<String, List<CatalogCohortMember>> loadCatalogCohortBatch(Set<String> platforms) {
    if (jdbcTemplate == null || platforms.isEmpty()) {
      return Map.of();
    }
    Instant now = Instant.now();
    Map<String, List<CatalogCohortMember>> result = new HashMap<>();
    List<String> missingPlatforms = new ArrayList<>();

    for (String platform : platforms) {
      CachedPlatformCohort cached = cohortCache.get(platform);
      if (cached != null && cached.expiresAt().isAfter(now)) {
        result.put(platform, cached.members());
      } else {
        missingPlatforms.add(platform);
      }
    }

    if (missingPlatforms.isEmpty()) {
      return result;
    }

    String placeholders = String.join(",", Collections.nCopies(missingPlatforms.size(), "?"));
    Timestamp cutoff = Timestamp.valueOf(LocalDateTime.now().minusDays(METRIC_RECENCY_DAYS));
    String sql =
        "WITH latest_metric AS ("
            + "SELECT DISTINCT ON (m.creator_id) "
            + "m.creator_id, UPPER(c.platform) AS platform, m.followers, m.avg_views, "
            + "m.freshness_status, m.collected_at "
            + "FROM public_creator_metric m "
            + "JOIN creator c ON m.creator_id = c.id "
            + "WHERE c.discovery_hidden = false "
            + "AND UPPER(c.platform) IN ("
            + placeholders
            + ") "
            + "ORDER BY m.creator_id, m.collected_at DESC, m.id DESC"
            + ") "
            + "SELECT creator_id, platform, followers, avg_views "
            + "FROM latest_metric "
            + "WHERE freshness_status = 'FRESH' "
            + "AND collected_at >= ? "
            + "AND followers IS NOT NULL AND followers >= 0 "
            + "AND avg_views IS NOT NULL AND avg_views > 0";

    List<Object> params = new ArrayList<>();
    params.addAll(missingPlatforms);
    params.add(cutoff);

    Map<String, List<CatalogCohortMember>> fetched = new HashMap<>();
    for (String p : missingPlatforms) {
      fetched.put(p, new ArrayList<>());
    }
    try {
      List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, params.toArray());
      for (Map<String, Object> row : rows) {
        UUID creatorId = (UUID) row.get("creator_id");
        String platform = safeTrim((String) row.get("platform"));
        Number followersNum = (Number) row.get("followers");
        Object avgViewsObj = row.get("avg_views");
        if (creatorId == null || platform == null || followersNum == null || avgViewsObj == null) {
          continue;
        }
        BigDecimal avgViews =
            avgViewsObj instanceof BigDecimal bd
                ? bd
                : new BigDecimal(avgViewsObj.toString());
        fetched
            .computeIfAbsent(platform.toUpperCase(Locale.ROOT), k -> new ArrayList<>())
            .add(new CatalogCohortMember(creatorId, followersNum.longValue(), avgViews));
      }
      Instant expiresAt = now.plus(COHORT_CACHE_TTL);
      for (Map.Entry<String, List<CatalogCohortMember>> e : fetched.entrySet()) {
        List<CatalogCohortMember> immutable = List.copyOf(e.getValue());
        cohortCache.put(e.getKey(), new CachedPlatformCohort(immutable, expiresAt));
        result.put(e.getKey(), immutable);
      }
    } catch (Exception e) {
      log.warn("Failed to load catalog cohort for platforms={}: {}", missingPlatforms, e.getMessage());
      for (String p : missingPlatforms) {
        result.putIfAbsent(p, List.of());
      }
    }
    return result;
  }

  private List<Collaboration> collectCandidateCollaborations(
      RecommendationCandidateProjection candidate, BatchPricingContext context) {
    Map<UUID, Collaboration> dedup = new LinkedHashMap<>();
    if (candidate.getCreatorId() != null) {
      for (Collaboration c :
          context.collaborationsByKey().getOrDefault(candidate.getCreatorId(), List.of())) {
        if (c.getId() != null) {
          dedup.put(c.getId(), c);
        }
      }
    }
    if (candidate.getMasterId() != null) {
      for (Collaboration c :
          context.collaborationsByKey().getOrDefault(candidate.getMasterId(), List.of())) {
        if (c.getId() != null) {
          dedup.put(c.getId(), c);
        }
      }
    }
    return new ArrayList<>(dedup.values());
  }

  private static String buildDeliverableSummary(List<DeliverableTarget> targets) {
    return targets.stream()
        .map(
            t ->
                t.quantity()
                    + "x "
                    + t.normalizedContentType()
                    + (t.assumed() ? " (assumed)" : ""))
        .reduce((a, b) -> a + " + " + b)
        .orElse("");
  }

  private static String buildBasis(List<ResolvedDeliverableFee> resolved, boolean assumedSingle) {
    String base =
        resolved.stream()
            .map(ResolvedDeliverableFee::basis)
            .distinct()
            .reduce((a, b) -> a + "; " + b)
            .orElse("");
    if (assumedSingle) {
      return base + " (assumed 1 deliverable from campaign content type)";
    }
    return base;
  }

  private static FeeEstimateDto quoteRequired(
      String basis, boolean assumedSingle, int totalQty, String summary) {
    return FeeEstimateDto.builder()
        .source(FeeEstimateSource.QUOTE_REQUIRED)
        .estimatedFeeVnd(null)
        .minFeeVnd(null)
        .maxFeeVnd(null)
        .unitFeeVnd(null)
        .quantity(totalQty > 0 ? totalQty : null)
        .deliverableSummary(summary)
        .assumedSingleDeliverable(assumedSingle)
        .basis(basis)
        .build();
  }

  private static String safeTrim(String s) {
    return s == null ? null : s.trim();
  }

  private record DeliverableTarget(String normalizedContentType, int quantity, boolean assumed) {}

  private record BenchmarkCalibration(double percentile, String basis) {}

  private record ResolvedDeliverableFee(
      FeeEstimateSource source,
      long unitVnd,
      long totalVnd,
      Long minTotalVnd,
      Long maxTotalVnd,
      String benchmarkLevel,
      String pricingConfidence,
      String basis) {}

  private static Comparator<MarketFeeBenchmark> benchmarkDeterminismComparator() {
    return Comparator.comparingLong(
            (MarketFeeBenchmark b) ->
                b.getFollowerMax() != null
                    ? b.getFollowerMax() - b.getFollowerMin()
                    : Long.MAX_VALUE)
        .thenComparing(
            MarketFeeBenchmark::getUpdatedAt,
            Comparator.nullsLast(Comparator.reverseOrder()))
        .thenComparing(
            MarketFeeBenchmark::getId,
            Comparator.nullsLast(Comparator.naturalOrder()));
  }

  static boolean isGeneralCompatibleDeliverable(String normalizedContentType) {
    return "VIDEO".equals(normalizedContentType)
        || "LONG_VIDEO".equals(normalizedContentType)
        || "POST".equals(normalizedContentType)
        || "STORY".equals(normalizedContentType);
  }

  public record CatalogCohortMember(UUID creatorId, long followers, BigDecimal avgViews) {}

  private record CachedPlatformCohort(List<CatalogCohortMember> members, Instant expiresAt) {}

  public record BatchPricingContext(
      Map<UUID, List<RateCardItem>> rateCardsByMasterId,
      Map<UUID, List<Collaboration>> collaborationsByKey,
      List<MarketFeeBenchmark> activeBenchmarks,
      Map<String, List<CatalogCohortMember>> catalogCohortByPlatform) {
    public static BatchPricingContext empty() {
      return new BatchPricingContext(Map.of(), Map.of(), List.of(), Map.of());
    }
  }
}
