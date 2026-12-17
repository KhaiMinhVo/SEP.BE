package com.influencermatch.backend.recommendation.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.influencermatch.backend.billing.service.SubscriptionService;
import com.influencermatch.backend.brand.model.BrandPattern;
import com.influencermatch.backend.brand.repository.BrandPatternRepository;
import com.influencermatch.backend.campaign.model.Campaign;
import com.influencermatch.backend.campaign.model.CampaignContext;
import com.influencermatch.backend.campaign.model.HistoricalCampaign;
import com.influencermatch.backend.campaign.model.RecommendationRun;
import com.influencermatch.backend.campaign.repository.CampaignContextRepository;
import com.influencermatch.backend.campaign.repository.HistoricalCampaignRepository;
import com.influencermatch.backend.campaign.repository.RecommendationRunRepository;
import com.influencermatch.backend.campaign.service.CampaignService;
import com.influencermatch.backend.creator.client.AiServiceClient;
import com.influencermatch.backend.creator.dto.RecommendationCandidateProjection;
import com.influencermatch.backend.creator.repository.PublicCreatorMetricRepository;
import com.influencermatch.backend.exception.BusinessException;
import com.influencermatch.backend.exception.ErrorCode;
import com.influencermatch.backend.recommendation.dto.*;
import com.influencermatch.backend.recommendation.engine.FourMemoryTopsisEngine;
import com.influencermatch.backend.recommendation.engine.confidence.model.ConfidenceAssessment;
import com.influencermatch.backend.recommendation.engine.phase0.Phase0Orchestrator;
import com.influencermatch.backend.recommendation.engine.phase0.model.NormalizedCandidateContext;
import com.influencermatch.backend.recommendation.engine.presentation.DeterministicReasoningGenerator;
import com.influencermatch.backend.recommendation.engine.presentation.DisplaySorter;
import com.influencermatch.backend.recommendation.engine.presentation.MmrReranker;
import com.influencermatch.backend.recommendation.engine.presentation.enums.DisplayMode;
import com.influencermatch.backend.recommendation.engine.presentation.enums.PriceStatus;
import com.influencermatch.backend.recommendation.engine.presentation.pricing.PriceStatusResolver;
import com.influencermatch.backend.relationship.enums.ShortlistStatus;
import com.influencermatch.backend.relationship.model.ShortlistItem;
import com.influencermatch.backend.relationship.repository.ShortlistItemRepository;
import com.influencermatch.backend.relationship.service.CampaignOwnershipService;
import com.influencermatch.backend.security.permission.Permission;
import com.influencermatch.backend.security.permission.Permissions;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class AiRecommendationService {

  private final SubscriptionService subscriptionService;
  private final CampaignOwnershipService ownership;
  private final CampaignContextRepository campaignContextRepository;
  private final PublicCreatorMetricRepository publicCreatorMetricRepository;
  private final HistoricalCampaignRepository historicalCampaignRepository;
  private final BrandPatternRepository brandPatternRepository;
  private final ShortlistItemRepository shortlistItemRepository;
  private final RecommendationRunRepository recommendationRunRepository;
  private final AiServiceClient aiServiceClient;
  private final ObjectMapper objectMapper;

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  private com.influencermatch.backend.creator.repository.PostRepository postRepository;

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  private com.influencermatch.backend.campaign.history.HistoricalEvidenceService historicalEvidenceService;

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  private FeeEstimationService feeEstimationService;

  private final com.influencermatch.backend.recommendation.engine.memory.M1HistoricalScorer m1Scorer =
      new com.influencermatch.backend.recommendation.engine.memory.M1HistoricalScorer();

  private boolean m1GateEnforced = false;

  public void setHistoricalEvidenceService(
      com.influencermatch.backend.campaign.history.HistoricalEvidenceService historicalEvidenceService) {
    this.historicalEvidenceService = historicalEvidenceService;
    this.m1GateEnforced = (historicalEvidenceService != null);
  }

  public void setJdbcTemplate(org.springframework.jdbc.core.JdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  public void setFeeEstimationService(FeeEstimationService feeEstimationService) {
    this.feeEstimationService = feeEstimationService;
  }

  public void setM1GateEnforced(boolean m1GateEnforced) {
    this.m1GateEnforced = m1GateEnforced;
  }

  public void setPostRepository(
      com.influencermatch.backend.creator.repository.PostRepository postRepository) {
    this.postRepository = postRepository;
  }

  private final Phase0Orchestrator phase0Orchestrator = new Phase0Orchestrator();
  private final FourMemoryTopsisEngine fourMemoryTopsisEngine = new FourMemoryTopsisEngine();
  private final DisplaySorter displaySorter = new DisplaySorter();
  private final MmrReranker mmrReranker = new MmrReranker();
  private final DeterministicReasoningGenerator deterministicReasoningGenerator = new DeterministicReasoningGenerator();

  @org.springframework.beans.factory.annotation.Autowired
  private com.influencermatch.backend.brand.repository.BrandContextRepository brandContexts;

  @org.springframework.beans.factory.annotation.Autowired
  private com.influencermatch.backend.campaign.service.CampaignM3ContextService m3;

  @org.springframework.beans.factory.annotation.Autowired
  private com.influencermatch.backend.campaign.embedding.CampaignEmbeddingStore m3Embeddings;

  @org.springframework.beans.factory.annotation.Autowired
  private CampaignService campaignService;

  @org.springframework.beans.factory.annotation.Autowired
  private RecommendationRequestStore recommendationRequests;

  @org.springframework.beans.factory.annotation.Autowired
  private com.influencermatch.backend.campaign.service.CampaignWriteLock campaignLocks;

  @Transactional
  public RecommendationResponseDto recommendKocs(
      UUID id,
      int limit,
      com.influencermatch.backend.campaign.enums.CandidateSource source,
      DisplayMode mode) {
    return run(id, limit, mode, source);
  }

  @Transactional
  public RecommendationResponseDto recommendKocs(
      UUID id, int limit, com.influencermatch.backend.campaign.enums.CandidateSource source) {
    return run(id, limit, DisplayMode.BEST_MATCH, source);
  }

  @Transactional
  public RecommendationResponseDto recommendKocs(
      UUID id, int limit,
      com.influencermatch.backend.campaign.enums.CandidateSource source,
      DisplayMode mode, List<UUID> creatorIds) {
    return run(id, limit, mode, source, creatorIds);
  }

  @Transactional
  public RecommendationResponseDto recommendKocs(
      UUID id,
      int limit,
      com.influencermatch.backend.campaign.enums.CandidateSource source,
      DisplayMode mode,
      List<UUID> creatorIds,
      String idempotencyKey,
      String revision) {
    Permissions.require(Permission.RUN_RECOMMENDATION);
    if (idempotencyKey == null || !idempotencyKey.matches("[A-Za-z0-9._:-]{1,100}"))
      throw new com.influencermatch.backend.exception.ValidationException(
          "Idempotency-Key is required (1-100 safe characters)");

    ownership.requireOwned(id);
    String requestHash = recommendationRequestHash(id, limit, source, mode, creatorIds);
    RecommendationResponseDto previous = recommendationRequests.replay(id, idempotencyKey, requestHash);
    if (previous != null)
      return previous;

    validateSelectedCreatorIds(id, source, creatorIds);
    campaignService.prepareForRecommendation(id, revision);
    requireShortlistNotEmpty(id);

    var context = m3.prepare(id);
    var embedding = m3Embeddings.ready(context.getEmbeddingSourceContextId());
    if (embedding == null)
      throw new com.influencermatch.backend.exception.CampaignEmbeddingPendingException(
          m3Embeddings.view(context.getEmbeddingSourceContextId()).status());

    previous = recommendationRequests.replayOrClaim(id, idempotencyKey, requestHash);
    if (previous != null)
      return previous;

    RecommendationResponseDto result = run(id, limit, mode, source, creatorIds);
    try {
      recommendationRequests.complete(id, idempotencyKey, objectMapper.writeValueAsString(result));
    } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
      throw new IllegalStateException("Could not store recommendation response", ex);
    }
    return result;
  }

  @Transactional(readOnly = true)
  public List<RecommendationRunView> runs(UUID id) {
    Permissions.require(Permission.VIEW_OWN_RECOMMENDATION);
    ownership.requireOwned(id);
    return recommendationRunRepository.findByCampaignIdOrderByCreatedAtDesc(id).stream()
        .map(RecommendationRunView::from)
        .toList();
  }

  private static final UUID DUMMY_UUID = UUID.fromString("00000000-0000-0000-0000-000000000000");

  /**
   * Flow 3 Core: Thực thi AI Recommendation theo Four-Memory Framework (default
   * DisplayMode.BEST_MATCH).
   */
  @Transactional
  public RecommendationResponseDto recommendKocs(UUID campaignId, int limit) {
    return recommendKocs(campaignId, limit, DisplayMode.BEST_MATCH);
  }

  /**
   * Flow 3 Core: Thực thi AI Recommendation theo Four-Memory Framework với
   * DisplayMode chỉ định.
   * Gồm: Two-Phase Quota Reservation -> Nạp 4 tầng bộ nhớ -> pgvector Search ->
   * Four-Memory Feature
   * Scorer -> Master-aware Grouping -> Post-Processing & Presentation -> XAI
   * Reasoning Card.
   */
  @Transactional(readOnly = true)
  public RecommendationPreflightDto preflightCheck(UUID campaignId, List<UUID> creatorIds) {
    Permissions.require(Permission.RUN_RECOMMENDATION);
    Campaign campaign = ownership.requireOwned(campaignId);
    Set<UUID> selectedIds = validateSelectedCreatorIds(
        campaignId,
        com.influencermatch.backend.campaign.enums.CandidateSource.SHORTLIST,
        creatorIds);
    requireShortlistNotEmpty(campaignId);

    Set<UUID> excludedIds = new HashSet<>();
    var preparedContext = m3.prepare(campaignId);
    JsonNode data = preparedContext != null ? preparedContext.getContextData() : null;
    if (data != null && data.has("excludedCreatorIds") && data.get("excludedCreatorIds").isArray()) {
      for (JsonNode idNode : data.get("excludedCreatorIds")) {
        try {
          excludedIds.add(UUID.fromString(idNode.asText()));
        } catch (Exception ignored) { }
      }
    }

    List<RecommendationCandidateProjection> rawCandidates = publicCreatorMetricRepository.findCandidatesByShortlist(
        campaignId, null, false, Set.of(DUMMY_UUID));

    if (!selectedIds.isEmpty()) {
      rawCandidates = rawCandidates.stream()
          .filter(c -> selectedIds.contains(c.getCreatorId()))
          .toList();
    }

    Map<UUID, RecommendationCandidateProjection> candMap = rawCandidates.stream()
        .filter(c -> c.getCreatorId() != null)
        .collect(Collectors.toMap(RecommendationCandidateProjection::getCreatorId, c -> c, (a, b) -> a));

    Map<UUID, List<com.influencermatch.backend.creator.model.Post>> postsByCreator = Collections.emptyMap();
    if (postRepository != null && !rawCandidates.isEmpty()) {
      List<UUID> candidateIds = rawCandidates.stream()
          .map(RecommendationCandidateProjection::getCreatorId)
          .filter(Objects::nonNull)
          .toList();
      List<com.influencermatch.backend.creator.model.Post> posts = postRepository.findByCreatorIdIn(candidateIds);
      if (posts != null && !posts.isEmpty()) {
        postsByCreator = posts.stream()
            .filter(p -> p != null && p.getCreator() != null && p.getCreator().getId() != null)
            .collect(Collectors.groupingBy(p -> p.getCreator().getId()));
      }
    }

    List<NormalizedCandidateContext> phase0Results = phase0Orchestrator.execute(rawCandidates, campaign, excludedIds, postsByCreator);
    Map<UUID, NormalizedCandidateContext> phase0Map = phase0Results.stream()
        .collect(Collectors.toMap(NormalizedCandidateContext::creatorId, r -> r, (a, b) -> a));

    int eligibleCount = 0;
    int pendingDataCount = 0;
    int ineligibleCount = 0;
    List<RecommendationPreflightDto.CandidatePreflightItem> items = new ArrayList<>();

    Collection<UUID> targetIds = !selectedIds.isEmpty() ? selectedIds : candMap.keySet();
    for (UUID cid : targetIds) {
      NormalizedCandidateContext ctx = phase0Map.get(cid);
      RecommendationCandidateProjection raw = candMap.get(cid);
      String name = raw != null ? (raw.getDisplayName() != null ? raw.getDisplayName() : raw.getUserName()) : null;
      String platform = raw != null ? raw.getPlatform() : null;

      if (ctx == null) {
        pendingDataCount++;
        items.add(RecommendationPreflightDto.CandidatePreflightItem.builder()
            .creatorId(cid)
            .creatorName(name)
            .platform(platform)
            .status("PENDING_VERIFICATION")
            .reasons(List.of("STALE_OR_MISSING_METRICS"))
            .build());
        continue;
      }

      List<String> combinedReasons = new ArrayList<>(ctx.eligibilityReasons());
      combinedReasons.addAll(ctx.dataQualityReasons());

      String status;
      if (ctx.campaignEligibility() == com.influencermatch.backend.recommendation.engine.phase0.enums.CampaignEligibility.INELIGIBLE) {
        status = "INELIGIBLE";
        ineligibleCount++;
      } else if (ctx.campaignEligibility() == com.influencermatch.backend.recommendation.engine.phase0.enums.CampaignEligibility.PENDING_VERIFICATION
          || !ctx.dataQualityReasons().isEmpty()) {
        status = "PENDING_VERIFICATION";
        pendingDataCount++;
      } else {
        status = "ELIGIBLE";
        eligibleCount++;
      }

      items.add(RecommendationPreflightDto.CandidatePreflightItem.builder()
          .creatorId(cid)
          .creatorName(name)
          .platform(platform)
          .status(status)
          .reasons(combinedReasons)
          .build());
    }

    return RecommendationPreflightDto.builder()
        .campaignId(campaignId)
        .totalCandidates(items.size())
        .eligibleCount(eligibleCount)
        .pendingDataCount(pendingDataCount)
        .ineligibleCount(ineligibleCount)
        .items(items)
        .build();
  }

  @Transactional
  public RecommendationResponseDto recommendKocs(
      UUID campaignId, int limit, DisplayMode displayMode) {
    return run(campaignId, limit, displayMode, null);
  }

  private RecommendationResponseDto run(
      UUID campaignId,
      int limit,
      DisplayMode displayMode,
      com.influencermatch.backend.campaign.enums.CandidateSource source) {
    return run(campaignId, limit, displayMode, source, null);
  }

  private RecommendationResponseDto run(
      UUID campaignId, int limit, DisplayMode displayMode,
      com.influencermatch.backend.campaign.enums.CandidateSource source,
      List<UUID> creatorIds) {
    DisplayMode mode = (displayMode != null) ? displayMode : DisplayMode.BEST_MATCH;
    Permissions.require(Permission.RUN_RECOMMENDATION);
    Campaign campaign = ownership.requireOwned(campaignId);
    Set<UUID> selectedIds = validateSelectedCreatorIds(campaignId, source, creatorIds);
    requireShortlistNotEmpty(campaignId);
    var preparedContext = m3.prepare(campaignId);
    var preparedEmbedding = m3Embeddings.ready(preparedContext.getEmbeddingSourceContextId());
    if (preparedEmbedding == null)
      throw new com.influencermatch.backend.exception.CampaignEmbeddingPendingException(
          m3Embeddings.view(preparedContext.getEmbeddingSourceContextId()).status());
    UUID brandProfileId = campaign.getBrandProfile().getId();

    // 1. Two-Phase Quota Reservation (Đặt trước Quota)
    UUID subscriptionId = null;

    try {
      // 2. Nạp Bối cảnh M3 (CampaignContext) & trích xuất danh sách bị từ chối
      // (Negative
      // Constraints)
      List<CampaignContext> contexts = List.of(preparedContext);
      int contextVersion = 1;
      Set<UUID> excludedIds = new HashSet<>();

      if (!contexts.isEmpty()) {
        CampaignContext activeContext = contexts.get(0);
        contextVersion = activeContext.getContextVersion();
        JsonNode data = activeContext.getContextData();
        if (data != null
            && data.has("excludedCreatorIds")
            && data.get("excludedCreatorIds").isArray()) {
          for (JsonNode idNode : data.get("excludedCreatorIds")) {
            try {
              excludedIds.add(UUID.fromString(idNode.asText()));
            } catch (Exception ignored) {
            }
          }
        }
      }

      // 3. Chuẩn bị truy vấn ngữ nghĩa (Query Brief) & sinh Vector 768 chiều
      String queryBrief = preparedEmbedding.text();
      String briefVectorStr = preparedEmbedding.vector();

      // 4. Ưu tiên truy vấn ứng viên ĐÃ CÓ TRONG SHORTLIST của Campaign
      boolean hasExcluded = !excludedIds.isEmpty();
      Collection<UUID> safeExcluded = hasExcluded ? excludedIds : Set.of(DUMMY_UUID);

      List<RecommendationCandidateProjection> rawCandidates = publicCreatorMetricRepository.findCandidatesByShortlist(
          campaignId, briefVectorStr, hasExcluded, safeExcluded);

      log.info("Retrieved {} candidates from campaign shortlist {}", rawCandidates.size(), campaignId);

      if (!selectedIds.isEmpty())
        rawCandidates = rawCandidates.stream()
            .filter(candidate -> selectedIds.contains(candidate.getCreatorId())).toList();

      if (rawCandidates.isEmpty())
        throw new BusinessException(
            ErrorCode.RECOMMENDATION_NO_CANDIDATES, "No eligible candidates in selected source");
      subscriptionId = subscriptionService.reserveRecommendationQuota(brandProfileId);
      log.info(
          "Reserved AI recommendation quota for brand {} with subscription {}",
          brandProfileId,
          subscriptionId);
      // 5. Phase 0: Eligibility Checking, Evidence Validation & Policy-Based
      // Normalization
      Map<UUID, List<com.influencermatch.backend.creator.model.Post>> postsByCreator = Collections.emptyMap();
      if (postRepository != null && !rawCandidates.isEmpty()) {
        List<UUID> candidateIds = rawCandidates.stream()
            .map(RecommendationCandidateProjection::getCreatorId)
            .filter(Objects::nonNull)
            .toList();
        List<com.influencermatch.backend.creator.model.Post> posts = postRepository.findByCreatorIdIn(candidateIds);
        if (posts != null && !posts.isEmpty()) {
          // Gom nhóm toàn bộ bài đăng theo creatorId để EvidenceValidator đánh giá đúng
          // Historical
          // Count
          // và tự động chọn chính xác cửa sổ 3 bài gần nhất qua selectRecentWindow()
          postsByCreator = posts.stream()
              .filter(
                  p -> p != null && p.getCreator() != null && p.getCreator().getId() != null)
              .collect(Collectors.groupingBy(p -> p.getCreator().getId()));
        }
      }

      List<NormalizedCandidateContext> phase0Results = phase0Orchestrator.execute(rawCandidates, campaign, excludedIds,
          postsByCreator);

      Map<UUID, NormalizedCandidateContext> phase0Map = phase0Results.stream()
          .collect(
              Collectors.toMap(NormalizedCandidateContext::creatorId, r -> r, (a, b) -> a));

      // 6. Phase 1-5: BẢNG XẾP HẠNG CHÍNH & PROVISIONAL
      var evidenceService = this.historicalEvidenceService != null
          ? this.historicalEvidenceService
          : new com.influencermatch.backend.campaign.history.HistoricalEvidenceService(historicalCampaignRepository);

      LocalDateTime scoringAsOf = LocalDateTime.now();
      LocalDateTime historyCutoff = scoringAsOf.minusMonths(24);

      List<com.influencermatch.backend.recommendation.engine.memory.LearnedM4Evaluator.BrandReviewRecord> brandReviews =
          Collections.emptyList();
      String m4HistoryReadStatus = "READ_FAILED";
      if (jdbcTemplate != null && brandProfileId != null) {
        try {
          brandReviews = com.influencermatch.backend.recommendation.engine.memory.M4ReviewHistory.select(
              jdbcTemplate, brandProfileId, campaignId, scoringAsOf);
          m4HistoryReadStatus = brandReviews.isEmpty() ? "EMPTY" : "AVAILABLE";
        } catch (Exception ex) {
          log.warn("Could not query brandReviews for M4 evaluation: {}", ex.getMessage());
        }
      }

      Function<RecommendationCandidateProjection, List<HistoricalCampaign>> historyProvider = cand -> {
        List<HistoricalCampaign> past = evidenceService.selectValidEvidenceAt(
            cand.getCreatorId(), cand.getMasterId(), scoringAsOf);
        if (past != null && !past.isEmpty()) {
          past = past.stream()
              .filter(hc -> hc != null
                  && (hc.getCollaboration() == null
                      || hc.getCollaboration().getCampaign() == null
                      || !Objects.equals(hc.getCollaboration().getCampaign().getId(), campaignId)))
              .toList();
        }
        return past != null ? past : Collections.emptyList();
      };

      boolean enforceM1 = this.m1GateEnforced || (this.historicalEvidenceService != null);

      // Filter candidates: Tách biệt hoàn toàn Main Ranking Pool (chỉ SCORE_READY),
      // Provisional Pool và Excluded Pool
      List<RecommendationCandidateProjection> scoreReadyCandidates = new ArrayList<>();
      List<RecommendationCandidateProjection> provisionalCandidates = new ArrayList<>();
      List<ExcludedCandidateDto> excludedCandidates = new ArrayList<>();

      for (RecommendationCandidateProjection cand : rawCandidates) {
        NormalizedCandidateContext p0 = phase0Map.get(cand.getCreatorId());
        if (p0 == null)
          continue;

        if (!p0.isCampaignEligible()) {
          log.info(
              "Candidate {} excluded: Ineligible for campaign: {}",
              cand.getCreatorId(),
              p0.eligibilityReasons());
          excludedCandidates.add(buildExcludedDto(cand, "INELIGIBLE", p0.eligibilityReasons()));
          continue;
        }

        // Phân luồng tường minh theo ScoringReadiness và M1 Gate (Phase 4)
        switch (p0.scoringReadiness()) {
          case SCORE_READY -> {
            boolean eligibleForMain = true;
            if (enforceM1) {
              List<HistoricalCampaign> past = historyProvider.apply(cand);
              String objective = (campaign != null && campaign.getObjective() != null)
                  ? campaign.getObjective().name()
                  : "AWARENESS";
              com.influencermatch.backend.recommendation.engine.memory.M1HistoricalScorer.M1Result m1Res =
                  m1Scorer.evaluate(past, objective, scoringAsOf);
              if (!m1Res.isAvailable()) {
                eligibleForMain = false;
                log.info(
                    "Candidate {} routed to provisional pool (fails M1 gate: collabs={}, brands={}): {}",
                    cand.getCreatorId(),
                    m1Res.eligibleCollaborations(),
                    m1Res.distinctBrandCount(),
                    m1Res.warnings());
              }
            }
            if (eligibleForMain) {
              scoreReadyCandidates.add(cand);
            } else {
              provisionalCandidates.add(cand);
            }
          }
          case PROVISIONAL -> {
            log.info(
                "Candidate {} routed to provisional pool (lacks full stability evidence): {}",
                cand.getCreatorId(),
                p0.dataQualityReasons());
            provisionalCandidates.add(cand);
          }
          case NOT_SCORABLE -> {
            log.info(
                "Candidate {} excluded: Not scorable under current SM2 policy: {}",
                cand.getCreatorId(),
                p0.dataQualityReasons());
            excludedCandidates.add(buildExcludedDto(cand, "NOT_SCORABLE", p0.dataQualityReasons()));
          }
          case INVALID_DATA -> {
            log.warn(
                "Candidate {} excluded: Data quality error (not a campaign violation): {}",
                cand.getCreatorId(),
                p0.dataQualityReasons());
            excludedCandidates.add(buildExcludedDto(cand, "INVALID_DATA", p0.dataQualityReasons()));
          }
        }
      }

      List<BrandPattern> brandPatterns = brandPatternRepository.findByBrandProfileId(brandProfileId);

      // Pricing Data Integration:
      // Trích xuất benchmark giá từ lịch sử hợp tác theo quy tắc chuẩn hóa:
      // 1. Phải thuộc đúng tài khoản Creator (Platform Account) đang xét (tránh lấy
      // nhầm giá TikTok
      // gán cho Instagram của cùng Master)
      // 2. Sắp xếp theo recordedAt giảm dần để lấy giao dịch hoàn tất gần nhất
      // 3. Nếu không có dữ liệu giá hợp lệ, tuyệt đối không bịa số liệu mà trả về
      // PRICE_UNKNOWN
      // (Zero Hallucination)
      Function<RecommendationCandidateProjection, PriceStatus> priceStatusProvider = cand -> {
        List<HistoricalCampaign> past = historyProvider.apply(cand);
        BigDecimal historicalFee = null;
        if (past != null && !past.isEmpty()) {
          List<HistoricalCampaign> platformSpecific = past.stream()
              .filter(
                  hc -> hc != null
                      && hc.getCreator() != null
                      && Objects.equals(hc.getCreator().getId(), cand.getCreatorId()))
              .sorted(
                  Comparator.comparing(
                      HistoricalCampaign::getRecordedAt,
                      Comparator.nullsLast(Comparator.reverseOrder())))
              .toList();

          for (HistoricalCampaign hc : platformSpecific) {
            if (hc.getCollaboration() != null && hc.getCollaboration().getAgreedFee() != null) {
              com.influencermatch.backend.collaboration.enums.CollaborationStatus st = hc.getCollaboration()
                  .getStatus();
              if (st == null
                  || st == com.influencermatch.backend.collaboration.enums.CollaborationStatus.COMPLETED) {
                historicalFee = hc.getCollaboration().getAgreedFee();
                break;
              }
            }
          }
        }
        return PriceStatusResolver.resolve(historicalFee, false, campaign);
      };

      List<FourMemoryTopsisEngine.EvaluatedCandidate> evaluatedReadyList = Collections.emptyList();
      if (!scoreReadyCandidates.isEmpty()) {
        evaluatedReadyList = fourMemoryTopsisEngine.evaluateAndRank(
            scoreReadyCandidates,
            phase0Map,
            campaign,
            historyProvider,
            brandPatterns,
            priceStatusProvider,
            brandReviews,
            scoringAsOf);
      }

      // Lấy weight vector của run: nếu bảng chính có ứng viên thì dùng weights của run, ngược lại dùng fallback
      com.influencermatch.backend.recommendation.engine.critic.model.EngineWeights runWeights = !evaluatedReadyList
          .isEmpty()
              ? evaluatedReadyList.get(0).weights()
              : fourMemoryTopsisEngine.getFallbackWeights(
                  campaign != null && campaign.getObjective() != null
                      ? campaign.getObjective().name()
                      : "AWARENESS");

      // Đánh giá sơ bộ (Provisional Reference Score) độc lập với cùng bộ trọng số runWeights
      List<FourMemoryTopsisEngine.EvaluatedCandidate> evaluatedProvisionalList = new ArrayList<>();
      for (RecommendationCandidateProjection cand : provisionalCandidates) {
        NormalizedCandidateContext p0 = phase0Map.get(cand.getCreatorId());
        List<HistoricalCampaign> past = historyProvider.apply(cand);
        PriceStatus pStatus = priceStatusProvider.apply(cand);
        evaluatedProvisionalList.add(
            fourMemoryTopsisEngine.evaluateSingle(
                cand, p0, campaign, past, brandPatterns, runWeights, pStatus, brandReviews, scoringAsOf));
      }

      // 7. Master-aware Grouping trên Main Ranking Pool (SCORE_READY)
      // Master Dedup diễn ra trước limit, dùng chung Comparator với Display Sorting
      Comparator<DisplaySorter.DisplayableItem> dedupComparator = DisplaySorter.resolveComparator(mode);
      Map<String, FourMemoryTopsisEngine.EvaluatedCandidate> uniqueKocs = new LinkedHashMap<>();
      for (FourMemoryTopsisEngine.EvaluatedCandidate item : evaluatedReadyList) {
        String masterKey = item.candidate().getMasterId() != null
            ? item.candidate().getMasterId().toString()
            : item.candidate().getCreatorId().toString();

        if (!uniqueKocs.containsKey(masterKey)) {
          uniqueKocs.put(masterKey, item);
        } else {
          FourMemoryTopsisEngine.EvaluatedCandidate existing = uniqueKocs.get(masterKey);
          if (dedupComparator.compare(item, existing) < 0) {
            uniqueKocs.put(masterKey, item);
          }
        }
      }

      // 8. Sắp xếp hiển thị và đa dạng hóa (Post-Processing & Presentation)
      int effectiveLimit = limit > 0 ? Math.min(limit, 50) : 30;
      List<FourMemoryTopsisEngine.EvaluatedCandidate> pool = new ArrayList<>(uniqueKocs.values());
      List<FourMemoryTopsisEngine.EvaluatedCandidate> topList;

      switch (mode) {
        case DIVERSIFIED_MATCH -> {
          // 1. Initial relevance ordering strictly by TOPSIS MatchScore
          List<FourMemoryTopsisEngine.EvaluatedCandidate> relevanceSorted = displaySorter.sort(pool,
              DisplayMode.BEST_MATCH);
          // 2. MMR diversity reranking with lambda = 0.70
          topList = mmrReranker.rerank(relevanceSorted, effectiveLimit, MmrReranker.DEFAULT_LAMBDA);
        }
        case BUDGET_READY_FIRST -> {
          // Bucketed by PriceStatus priority, then MatchScore descending
          List<FourMemoryTopsisEngine.EvaluatedCandidate> budgetSorted = displaySorter.sort(pool,
              DisplayMode.BUDGET_READY_FIRST);
          topList = budgetSorted.stream().limit(effectiveLimit).toList();
        }
        case BEST_MATCH -> {
          // Pure relevance: strictly ordered by TOPSIS MatchScore descending without diversity perturbation
          List<FourMemoryTopsisEngine.EvaluatedCandidate> matchSorted = displaySorter.sort(pool,
              DisplayMode.BEST_MATCH);
          topList = matchSorted.stream().limit(effectiveLimit).toList();
        }
        default -> {
          List<FourMemoryTopsisEngine.EvaluatedCandidate> matchSorted = displaySorter.sort(pool,
              DisplayMode.BEST_MATCH);
          topList = matchSorted.stream().limit(effectiveLimit).toList();
        }
      }

      // 9. Tích hợp XAI Engine cho Bảng chính (recommendations)
      FeeEstimationService.BatchPricingContext mainPricingContext =
          feeEstimationService != null
              ? feeEstimationService.prepareBatchContext(
                  topList.stream().map(FourMemoryTopsisEngine.EvaluatedCandidate::candidate).toList())
              : FeeEstimationService.BatchPricingContext.empty();
      List<CreatorRecommendationItemDto> recommendationItems = new ArrayList<>();
      for (FourMemoryTopsisEngine.EvaluatedCandidate item : topList) {
        ScoreBreakdownDto breakdown = fourMemoryTopsisEngine.toScoreBreakdownDto(item);
        breakdown.setM1EvidenceWarnings(m1Scorer.evaluate(historyProvider.apply(item.candidate()),
            campaign.getObjective() != null ? campaign.getObjective().name() : "AWARENESS", scoringAsOf).warnings());
        ReasoningCardDto reasoning = fetchReasoningCard(item.candidate(), campaign, breakdown, item.confidence());

        Optional<ShortlistItem> shortlistItemOpt = shortlistItemRepository.findByCampaignIdAndCreatorId(
            campaignId, item.candidate().getCreatorId());
        boolean inShortlist = shortlistItemOpt.isPresent()
            && shortlistItemOpt.get().getStatus() != ShortlistStatus.REMOVED;
        ShortlistStatus itemStatus = shortlistItemOpt.map(ShortlistItem::getStatus).orElse(null);

        recommendationItems.add(
            CreatorRecommendationItemDto.builder()
                .creatorId(item.candidate().getCreatorId())
                .masterId(item.candidate().getMasterId())
                .platform(item.candidate().getPlatform())
                .displayName(
                    item.candidate().getDisplayName() != null
                        ? item.candidate().getDisplayName()
                        : item.candidate().getUserName())
                .userName(item.candidate().getUserName())
                .avatarUrl(item.candidate().getAvatarUrl())
                .followers(item.candidate().getFollowers())
                .avgViews(item.candidate().getAvgViews())
                .avgLikes(item.candidate().getAvgLikes())
                .engagementRate(item.candidate().getEngagementRate())
                .niche(item.candidate().getNiche())
                .category(item.candidate().getCategory())
                .creatorType(item.candidate().getCreatorType())
                .isClaimed(item.candidate().getMasterId() != null)
                .isInShortlist(inShortlist)
                .shortlistStatus(itemStatus)
                .finalScore(breakdown.getFinalScore())
                .scoreBreakdown(breakdown)
                .reasoning(reasoning)
                .priceStatus(item.priceStatus())
                .isScoreReady(true)
                .isProvisional(false)
                .recommendationTier("HISTORY_SUPPORTED")
                .feeEstimate(
                    feeEstimationService != null
                        ? feeEstimationService.estimate(campaign, item.candidate(), mainPricingContext)
                        : null)
                .build());
      }

      // 10. Master-aware Grouping trên Provisional Pool & Xây dựng danh sách Provisional tách bạch hoàn toàn
      Set<String> recommendedMasterKeys = topList.stream()
          .map(
              item -> item.candidate().getMasterId() != null
                  ? item.candidate().getMasterId().toString()
                  : item.candidate().getCreatorId().toString())
          .collect(Collectors.toSet());

      Map<String, FourMemoryTopsisEngine.EvaluatedCandidate> uniqueProvisionalKocs = new LinkedHashMap<>();
      for (FourMemoryTopsisEngine.EvaluatedCandidate item : evaluatedProvisionalList) {
        String masterKey = item.candidate().getMasterId() != null
            ? item.candidate().getMasterId().toString()
            : item.candidate().getCreatorId().toString();

        if (recommendedMasterKeys.contains(masterKey)) {
          continue; // Creator Master này đã có kênh đại diện trong Bảng chính
        }

        if (!uniqueProvisionalKocs.containsKey(masterKey)) {
          uniqueProvisionalKocs.put(masterKey, item);
        } else {
          FourMemoryTopsisEngine.EvaluatedCandidate existing = uniqueProvisionalKocs.get(masterKey);
          if (dedupComparator.compare(item, existing) < 0) {
            uniqueProvisionalKocs.put(masterKey, item);
          }
        }
      }

      List<FourMemoryTopsisEngine.EvaluatedCandidate> sortedProvisional = displaySorter
          .sort(new ArrayList<>(uniqueProvisionalKocs.values()), mode);
      List<FourMemoryTopsisEngine.EvaluatedCandidate> topProvisional = sortedProvisional.stream().limit(effectiveLimit)
          .toList();

      FeeEstimationService.BatchPricingContext provisionalPricingContext =
          feeEstimationService != null
              ? feeEstimationService.prepareBatchContext(
                  topProvisional.stream()
                      .map(FourMemoryTopsisEngine.EvaluatedCandidate::candidate)
                      .toList())
              : FeeEstimationService.BatchPricingContext.empty();
      List<CreatorRecommendationItemDto> provisionalItems = new ArrayList<>();
      for (FourMemoryTopsisEngine.EvaluatedCandidate item : topProvisional) {
        ScoreBreakdownDto breakdown = fourMemoryTopsisEngine.toScoreBreakdownDto(item);
        breakdown.setM1EvidenceWarnings(m1Scorer.evaluate(historyProvider.apply(item.candidate()),
            campaign.getObjective() != null ? campaign.getObjective().name() : "AWARENESS", scoringAsOf).warnings());
        ReasoningCardDto reasoning = fetchReasoningCard(item.candidate(), campaign, breakdown, item.confidence());

        Optional<ShortlistItem> shortlistItemOpt = shortlistItemRepository.findByCampaignIdAndCreatorId(
            campaignId, item.candidate().getCreatorId());
        boolean inShortlist = shortlistItemOpt.isPresent()
            && shortlistItemOpt.get().getStatus() != ShortlistStatus.REMOVED;
        ShortlistStatus itemStatus = shortlistItemOpt.map(ShortlistItem::getStatus).orElse(null);

        provisionalItems.add(
            CreatorRecommendationItemDto.builder()
                .creatorId(item.candidate().getCreatorId())
                .masterId(item.candidate().getMasterId())
                .platform(item.candidate().getPlatform())
                .displayName(
                    item.candidate().getDisplayName() != null
                        ? item.candidate().getDisplayName()
                        : item.candidate().getUserName())
                .userName(item.candidate().getUserName())
                .avatarUrl(item.candidate().getAvatarUrl())
                .followers(item.candidate().getFollowers())
                .avgViews(item.candidate().getAvgViews())
                .avgLikes(item.candidate().getAvgLikes())
                .engagementRate(item.candidate().getEngagementRate())
                .niche(item.candidate().getNiche())
                .category(item.candidate().getCategory())
                .creatorType(item.candidate().getCreatorType())
                .isClaimed(item.candidate().getMasterId() != null)
                .isInShortlist(inShortlist)
                .shortlistStatus(itemStatus)
                .finalScore(breakdown.getFinalScore())
                .scoreBreakdown(breakdown)
                .reasoning(reasoning)
                .priceStatus(item.priceStatus())
                .isScoreReady(false)
                .isProvisional(true)
                .recommendationTier("LIMITED_HISTORY")
                .feeEstimate(
                    feeEstimationService != null
                        ? feeEstimationService.estimate(
                            campaign, item.candidate(), provisionalPricingContext)
                        : null)
                .build());
      }

      // 11. Lưu vết RecommendationRun & Immutable Scoring Snapshot (Phase 5 Audit Trail)
      ObjectNode runMetadata = objectMapper.createObjectNode();
      runMetadata.put("scoringAsOf", scoringAsOf.toString());
      runMetadata.put("historyCutoff", historyCutoff.toString());
      runMetadata.put("evidencePolicyVersion", "collaboration-completion-evidence-v1");
      runMetadata.put("historySelectionPolicyVersion", "historical-evidence-asof-v1");
      runMetadata.put("m1PolicyVersion", "m1-strict-complete-case-v1");
      runMetadata.put("m4PolicyVersion", "m4-evidence-v1");
      runMetadata.put("m4HistorySelectionPolicyVersion", com.influencermatch.backend.recommendation.engine.memory.M4ReviewHistory.POLICY);
      runMetadata.put("m4HistoryWindowMonths", com.influencermatch.backend.recommendation.engine.memory.M4ReviewHistory.WINDOW_MONTHS);
      runMetadata.put("m4HistoryCutoff", historyCutoff.toString());
      runMetadata.put("m4ExcludedCampaignId", campaignId.toString());
      runMetadata.put("m4ReviewEvidenceCount", brandReviews.size());
      runMetadata.put("m4HistoryReadStatus", m4HistoryReadStatus);
      ArrayNode m1WNode = runMetadata.putArray("m1Weights");
      m1WNode.add(com.influencermatch.backend.recommendation.engine.memory.M1HistoricalScorer.WEIGHT_R)
          .add(com.influencermatch.backend.recommendation.engine.memory.M1HistoricalScorer.WEIGHT_T)
          .add(com.influencermatch.backend.recommendation.engine.memory.M1HistoricalScorer.WEIGHT_K);

      ArrayNode effWNode = runMetadata.putArray("effectiveWeights");
      effWNode.add(runWeights.w1()).add(runWeights.w2()).add(runWeights.w3()).add(runWeights.w4());

      if (runWeights.criticWeights() != null) {
        ArrayNode criticWNode = runMetadata.putArray("criticWeights");
        for (double w : runWeights.criticWeights()) {
          criticWNode.add(w);
        }
      } else {
        runMetadata.putNull("criticWeights");
      }

      if (runWeights.businessWeights() != null) {
        ArrayNode busWNode = runMetadata.putArray("businessWeights");
        for (double w : runWeights.businessWeights()) {
          busWNode.add(w);
        }
      } else {
        runMetadata.putNull("businessWeights");
      }

      runMetadata.put("lambdaUsed", runWeights.lambdaUsed());
      runMetadata.put("weightingMode", "BUSINESS_FALLBACK".equalsIgnoreCase(runWeights.mode()) ? "FALLBACK_PRIOR" : "DYNAMIC_BLENDED");
      runMetadata.put("rankingMode", mode.name());
      runMetadata.put("mainPoolSize", recommendationItems.size());
      runMetadata.put("provisionalPoolSize", provisionalItems.size());
      runMetadata.put("excludedCount", excludedCandidates.size());
      // Coverage is independent of top-N display and Master deduplication. No hidden scores are published.
      var evaluatedIds = new java.util.LinkedHashSet<UUID>();
      evaluatedReadyList.forEach(item -> evaluatedIds.add(item.candidate().getCreatorId()));
      evaluatedProvisionalList.forEach(item -> evaluatedIds.add(item.candidate().getCreatorId()));
      runMetadata.set("evaluatedCreatorIds", objectMapper.valueToTree(evaluatedIds));
      runMetadata.put("evaluatedCount", evaluatedIds.size());

      List<CreatorRecommendationItemDto> allSnapshotItems = new ArrayList<>(recommendationItems);
      allSnapshotItems.addAll(provisionalItems);

      ObjectNode snapshotNode = objectMapper.createObjectNode();
      snapshotNode.put("schemaVersion", "2.0");
      snapshotNode.set("runMetadata", runMetadata);
      snapshotNode.set("recommendations", objectMapper.valueToTree(recommendationItems));
      snapshotNode.set("provisionalRecommendations", objectMapper.valueToTree(provisionalItems));
      snapshotNode.set("candidates", objectMapper.valueToTree(allSnapshotItems));

      RecommendationRun run = recommendationRunRepository.save(
          RecommendationRun.builder()
              .campaign(campaign)
              .brandProfile(campaign.getBrandProfile())
              .contextVersion(contextVersion)
              .campaignContextId(preparedContext.getId())
              .embeddingContextId(preparedEmbedding.contextId())
              .embeddingJobId(preparedEmbedding.jobId())
              .embeddingModel(preparedEmbedding.model())
              .embeddingModelVersion(preparedEmbedding.modelVersion())
              .candidateSource("SHORTLIST")
              .brandContextId(preparedContext.getBrandContextId())
              .brandContextVersion(
                  preparedContext.getBrandContextId() == null
                      ? null
                      : brandContexts
                          .findById(preparedContext.getBrandContextId())
                          .map(
                              com.influencermatch.backend.brand.model.BrandContext::getContextVersion)
                          .orElse(null))
              .scoringPolicyVersion("sp01-evidence-v3-coverage")
              .scoringSnapshot(snapshotNode)
              .status("COMPLETED")
              .candidatesCount(allSnapshotItems.size())
              .queryBrief(queryBrief)
              .build());

      return RecommendationResponseDto.builder()
          .recommendationRunId(run.getId())
          .campaignId(campaignId)
          .contextVersion(contextVersion)
          .totalCandidates(allSnapshotItems.size())
          .recommendations(recommendationItems)
          .provisionalRecommendations(provisionalItems)
          .excludedCandidates(excludedCandidates)
          .runMetadata(runMetadata)
          .build();

    } catch (Exception e) {
      // Rollback hoàn trả Quota nếu có bất kỳ ngoại lệ nào xảy ra trong quá trình xử
      // lý
      if (subscriptionId != null)
        subscriptionService.releaseRecommendationQuota(subscriptionId);
      log.error(
          "AI recommendation failed for campaign {}, rolled back quota: {}",
          campaignId,
          e.getMessage());
      if (e instanceof BusinessException) {
        throw e;
      }
      throw new BusinessException(
          ErrorCode.INTERNAL_ERROR, "Failed to run AI recommendation: " + e.getMessage());
    }
  }

  private Set<UUID> validateSelectedCreatorIds(
      UUID campaignId,
      com.influencermatch.backend.campaign.enums.CandidateSource source,
      List<UUID> creatorIds) {
    if (source == com.influencermatch.backend.campaign.enums.CandidateSource.DISCOVERY)
      throw new com.influencermatch.backend.exception.BadRequestException(
          "Add creators to the campaign shortlist before running AI scoring");
    Set<UUID> selectedIds = creatorIds == null ? Set.of() : new LinkedHashSet<>(creatorIds);
    if (creatorIds != null
        && (creatorIds.isEmpty()
            || creatorIds.size() > 100
            || selectedIds.contains(null)
            || selectedIds.size() != creatorIds.size()
            || source != com.influencermatch.backend.campaign.enums.CandidateSource.SHORTLIST))
      throw new com.influencermatch.backend.exception.ValidationException(
          "creatorIds requires 1-100 distinct channels and candidateSource=SHORTLIST");
    if (!selectedIds.isEmpty()) {
      Set<UUID> activeIds = new HashSet<>();
      for (var item : shortlistItemRepository.findByCampaignIdAndCreatorIdIn(campaignId, selectedIds))
        if (item.getStatus() != ShortlistStatus.REMOVED)
          activeIds.add(item.getCreator().getId());
      if (!activeIds.equals(selectedIds))
        throw new com.influencermatch.backend.exception.ValidationException(
            "Every selected channel must belong to this campaign's active shortlist");
    }
    return selectedIds;
  }

  private void requireShortlistNotEmpty(UUID campaignId) {
    if (shortlistItemRepository.countByCampaignIdAndStatusNot(campaignId, ShortlistStatus.REMOVED) == 0)
      throw new BusinessException(
          ErrorCode.RECOMMENDATION_NO_CANDIDATES,
          "Campaign shortlist is empty. Select creators from discovery first");
  }

  private ExcludedCandidateDto buildExcludedDto(
      RecommendationCandidateProjection cand, String exclusionType, List<String> reasons) {
    String displayName =
        cand.getDisplayName() != null ? cand.getDisplayName() : cand.getUserName();
    String message = resolveExclusionMessage(exclusionType, reasons);
    return ExcludedCandidateDto.builder()
        .creatorId(cand.getCreatorId())
        .masterId(cand.getMasterId())
        .platform(cand.getPlatform())
        .displayName(displayName)
        .userName(cand.getUserName())
        .avatarUrl(cand.getAvatarUrl())
        .exclusionType(exclusionType)
        .reasons(reasons != null ? reasons : List.of())
        .message(message)
        .build();
  }

  private String resolveExclusionMessage(String exclusionType, List<String> reasons) {
    if (reasons == null || reasons.isEmpty()) {
      return "INELIGIBLE".equalsIgnoreCase(exclusionType)
          ? "Ứng viên không thỏa mãn điều kiện chiến dịch"
          : "Dữ liệu ứng viên không đủ điều kiện chấm điểm";
    }
    List<String> messages = new ArrayList<>();
    for (String r : reasons) {
      if (r.contains("PLATFORM_MISMATCH")) {
        messages.add("Nền tảng không khớp yêu cầu của chiến dịch");
      } else if (r.contains("EXCLUDED_BY_FEEDBACK")) {
        messages.add("Ứng viên đã bị từ chối trong chiến dịch này");
      } else if (r.contains("ACCOUNT_INACTIVE")) {
        messages.add("Tài khoản không hoạt động");
      } else if (r.contains("SHORT_WINDOW_INSUFFICIENT_POSTS")) {
        messages.add("Không đủ bài đăng để đánh giá độ ổn định");
      } else if (r.contains("DATA_QUALITY_ERROR") || r.contains("INVALID_METRICS")) {
        messages.add("Chỉ số dữ liệu không hợp lệ");
      } else {
        messages.add(r);
      }
    }
    return String.join("; ", messages);
  }

  private String recommendationRequestHash(
      UUID campaignId,
      int limit,
      com.influencermatch.backend.campaign.enums.CandidateSource source,
      DisplayMode mode,
      List<UUID> creatorIds) {
    var request = objectMapper.createObjectNode();
    request.put("campaignId", campaignId.toString());
    request.put("candidateSource", source == null ? null : source.name());
    request.put("displayMode", mode == null ? DisplayMode.BEST_MATCH.name() : mode.name());
    request.put("limit", limit);
    if (creatorIds == null)
      request.putNull("creatorIds");
    else
      request.set("creatorIds", objectMapper.valueToTree(creatorIds));
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256")
                  .digest(request.toString().getBytes(StandardCharsets.UTF_8)));
    } catch (Exception ex) {
      throw new IllegalStateException("Could not fingerprint recommendation request", ex);
    }
  }

  /**
   * Flow 6.1 Four-Memory Feature Scorer & Fixed-Ideal TOPSIS Engine: Chấm điểm
   * độc lập 4 tầng bộ
   * nhớ (SM1..SM4) trên thang chuẩn hóa [0, 1] và xếp hạng bằng thuật toán
   * Fixed-Ideal TOPSIS theo
   * trọng số mục tiêu Campaign (w_j).
   */
  public ScoreBreakdownDto calculateFourMemoryScores(
      RecommendationCandidateProjection cand, Campaign campaign, UUID brandProfileId) {
    return calculateFourMemoryScores(cand, campaign, brandProfileId, null);
  }

  public ScoreBreakdownDto calculateFourMemoryScores(
      RecommendationCandidateProjection cand,
      Campaign campaign,
      UUID brandProfileId,
      NormalizedCandidateContext p0) {

    List<HistoricalCampaign> pastCampaigns = historicalCampaignRepository.findByCreatorId(cand.getCreatorId());
    if (pastCampaigns.isEmpty() && cand.getMasterId() != null) {
      pastCampaigns = historicalCampaignRepository.findByMasterId(cand.getMasterId());
    }
    UUID currentCampaignId = (campaign != null) ? campaign.getId() : null;
    if (pastCampaigns != null && !pastCampaigns.isEmpty() && currentCampaignId != null) {
      pastCampaigns = pastCampaigns.stream()
          .filter(hc -> hc != null
              && (hc.getCollaboration() == null
                  || hc.getCollaboration().getCampaign() == null
                  || !Objects.equals(hc.getCollaboration().getCampaign().getId(), currentCampaignId)))
          .toList();
    }

    List<BrandPattern> patterns = (brandProfileId != null)
        ? brandPatternRepository.findByBrandProfileId(brandProfileId)
        : Collections.emptyList();

    FourMemoryTopsisEngine.EvaluatedCandidate evaluated = fourMemoryTopsisEngine.evaluateSingle(cand, p0, campaign,
        pastCampaigns, patterns);

    ScoreBreakdownDto breakdown = fourMemoryTopsisEngine.toScoreBreakdownDto(evaluated);
    breakdown.setM1EvidenceWarnings(m1Scorer.evaluate(pastCampaigns,
        campaign.getObjective() != null ? campaign.getObjective().name() : "AWARENESS", LocalDateTime.now()).warnings());
    return breakdown;
  }

  private ReasoningCardDto fetchReasoningCard(
      RecommendationCandidateProjection cand, Campaign campaign, ScoreBreakdownDto breakdown) {
    return fetchReasoningCard(cand, campaign, breakdown, null);
  }

  private ReasoningCardDto fetchReasoningCard(
      RecommendationCandidateProjection cand,
      Campaign campaign,
      ScoreBreakdownDto breakdown,
      ConfidenceAssessment confidence) {

    double candEr = cand.getEngagementRate() != null ? cand.getEngagementRate().doubleValue() : 0.0;
    Double erViews = (cand.getAvgViews() != null
        && cand.getAvgViews().doubleValue() > 0
        && cand.getAvgLikes() != null)
            ? (cand.getAvgLikes().doubleValue() / cand.getAvgViews().doubleValue()) * 100.0
            : null;

    ExplainRequestDto explainReq = ExplainRequestDto.builder()
        .creatorName(cand.getDisplayName() != null ? cand.getDisplayName() : cand.getUserName())
        .followers(cand.getFollowers() != null ? cand.getFollowers() : 0L)
        // The Python explanation API uses percentage units; persisted metrics are ratios.
        .engagementRate(candEr * 100.0)
        .engagementRateViews(erViews)
        .platform(cand.getPlatform() != null ? cand.getPlatform() : "TIKTOK")
        .niche(cand.getNiche() != null ? cand.getNiche() : "general")
        .category(cand.getCategory() != null ? cand.getCategory() : "Lifestyle")
        .creatorType(cand.getCreatorType() != null ? cand.getCreatorType() : "KOC")
        .avgViews(cand.getAvgViews() != null ? cand.getAvgViews().doubleValue() : 0.0)
        .avgLikes(cand.getAvgLikes() != null ? cand.getAvgLikes().doubleValue() : 0.0)
        .similarityScore(cand.getSemanticScore() != null ? cand.getSemanticScore() : 0.50)
        .campaignBrief(
            campaign.getProductService() != null
                ? campaign.getProductService()
                : campaign.getName())
        .build();

    try {
      ExplainResponseDto response = aiServiceClient.getExplanation(explainReq);
      if (response != null
          && response.isExplanationAvailable()
          && response.getSummary() != null
          && !response.getSummary().isBlank()) {
        List<String> combinedReasons = new ArrayList<>();
        if (response.getReasons() != null) {
          combinedReasons.addAll(response.getReasons());
        }
        List<String> warnings = (confidence != null && confidence.evidenceWarnings() != null)
            ? confidence.evidenceWarnings()
            : Collections.emptyList();
        for (String warning : warnings) {
          combinedReasons.add("Lưu ý: " + warning);
        }
        return ReasoningCardDto.builder()
            .summary(response.getSummary())
            .reasons(combinedReasons)
            .explanationAvailable(true)
            .evidenceWarnings(warnings)
            .build();
      }
    } catch (Exception e) {
      log.warn(
          "AI service explanation call failed for creator {}, falling back to deterministic"
              + " template: {}",
          cand.getCreatorId(),
          e.getMessage());
    }

    return deterministicReasoningGenerator.generate(cand, campaign, breakdown, confidence);
  }

  /**
   * Phase 4: Feedback Loop & Tiến hóa bối cảnh M3 (Negative Constraints). Brand
   * từ chối hoặc phản
   * hồi về KOC -> Bổ sung vào excludedCreatorIds, lưu feedbackHistory, tiến hóa
   * phiên bản
   * CampaignContext (v_N + 1), cập nhật M4 BrandPattern. QUY TẮC AN TOÀN: Tuyệt
   * đối không thay đổi
   * ngân sách hoặc lĩnh vực của Campaign!
   */
  @Transactional
  public RecommendationFeedbackResponse processFeedback(
      UUID campaignId, RecommendationFeedbackRequest request) {
    Permissions.require(Permission.RUN_RECOMMENDATION);
    Campaign campaign = campaignLocks.owned(campaignId);

    String action = request.getAction() != null ? request.getAction().trim().toUpperCase() : "REJECT";
    UUID creatorId = request.getCreatorId();

    List<CampaignContext> contexts = campaignContextRepository.findByCampaignIdOrderByContextVersionDesc(campaignId);

    int prevVersion = 1;
    CampaignContext activeContext = null;
    ObjectNode dataNode;

    if (!contexts.isEmpty()) {
      activeContext = contexts.get(0);
      prevVersion = activeContext.getContextVersion();
      JsonNode existingData = activeContext.getContextData();
      if (existingData instanceof ObjectNode) {
        dataNode = (ObjectNode) existingData.deepCopy();
      } else if (existingData != null) {
        dataNode = (ObjectNode) objectMapper.valueToTree(existingData);
      } else {
        dataNode = objectMapper.createObjectNode();
      }
    } else {
      dataNode = objectMapper.createObjectNode();
      dataNode.put("budgetMin", campaign.getBudgetMin());
      dataNode.put("budgetMax", campaign.getBudgetMax());
      if (campaign.getPlatforms() != null) {
        dataNode.set("platforms", objectMapper.valueToTree(campaign.getPlatforms()));
      }
      if (campaign.getNiches() != null) {
        dataNode.set("niches", objectMapper.valueToTree(campaign.getNiches()));
      }
    }

    // Đảm bảo mảng excludedCreatorIds tồn tại
    ArrayNode excludedArray;
    if (dataNode.has("excludedCreatorIds") && dataNode.get("excludedCreatorIds").isArray()) {
      excludedArray = (ArrayNode) dataNode.get("excludedCreatorIds");
    } else {
      excludedArray = objectMapper.createArrayNode();
      dataNode.set("excludedCreatorIds", excludedArray);
    }

    // Đảm bảo mảng feedbackHistory tồn tại
    ArrayNode feedbackArray;
    if (dataNode.has("feedbackHistory") && dataNode.get("feedbackHistory").isArray()) {
      feedbackArray = (ArrayNode) dataNode.get("feedbackHistory");
    } else {
      feedbackArray = objectMapper.createArrayNode();
      dataNode.set("feedbackHistory", feedbackArray);
    }

    // 1. Ghi nhận sở thích mềm vào feedbackHistory để M4 phân tích
    ObjectNode feedbackEntry = objectMapper.createObjectNode();
    feedbackEntry.put("creatorId", creatorId.toString());
    feedbackEntry.put("action", action);
    if (request.getReasonCode() != null) {
      feedbackEntry.put("reasonCode", request.getReasonCode());
    }
    if (request.getReasonNote() != null) {
      feedbackEntry.put("reasonNote", request.getReasonNote());
    }
    feedbackEntry.put("timestamp", LocalDateTime.now().toString());
    feedbackArray.add(feedbackEntry);

    // 2. Nếu REJECT: Bổ sung creatorId vào excludedCreatorIds nếu chưa có
    // (Idempotent)
    if ("REJECT".equalsIgnoreCase(action)) {
      boolean alreadyPresent = false;
      for (JsonNode node : excludedArray) {
        if (creatorId.toString().equalsIgnoreCase(node.asText())) {
          alreadyPresent = true;
          break;
        }
      }
      if (!alreadyPresent) {
        excludedArray.add(creatorId.toString());
      }
    }

    // 3. Quy tắc an toàn: Tuyệt đối KHÔNG thay đổi campaign.budgetMax, budgetMin,
    // hay niches
    // Campaign entity trên database hoàn toàn giữ nguyên giá trị ban đầu.

    // 4. Tiến hóa phiên bản: Lưu trữ bản ghi cũ (active = false), tạo bản ghi mới
    // (contextVersion =
    // v_N + 1)
    if (activeContext != null) {
      activeContext.setActive(false);
      activeContext.setArchivedAt(LocalDateTime.now());
      campaignContextRepository.saveAndFlush(activeContext);
    }

    int nextVersion = (activeContext != null) ? prevVersion + 1 : 1;
    CampaignContext newContext = CampaignContext.builder()
        .campaign(campaign)
        .contextVersion(nextVersion)
        .brandContextId(activeContext == null ? null : activeContext.getBrandContextId())
        .embeddingSourceContextId(
            activeContext == null ? null : activeContext.getEmbeddingSourceContextId())
        .contextData(dataNode)
        .active(true)
        .build();
    campaignContextRepository.save(newContext);

    // 5. Ghi nhận mô thức dài hạn M4 (BrandPattern)
    if (campaign.getBrandProfile() != null && request.getReasonCode() != null) {
      try {
        UUID brandProfileId = campaign.getBrandProfile().getId();
        BrandPattern pattern = brandPatternRepository
            .findByBrandProfileIdAndPatternType(brandProfileId, "REJECTION_FEEDBACK")
            .orElseGet(
                () -> BrandPattern.builder()
                    .brandProfile(campaign.getBrandProfile())
                    .patternType("REJECTION_FEEDBACK")
                    .confidence(BigDecimal.valueOf(0.5))
                    .evidenceCount(0)
                    .learnedAt(LocalDateTime.now())
                    .build());

        pattern.setEvidenceCount(pattern.getEvidenceCount() + 1);
        pattern.setConfidence(
            BigDecimal.valueOf(Math.min(1.0, 0.5 + 0.05 * pattern.getEvidenceCount())));
        pattern.setLearnedAt(LocalDateTime.now());

        ObjectNode patternValue = (pattern.getPatternValue() instanceof ObjectNode)
            ? (ObjectNode) pattern.getPatternValue()
            : objectMapper.createObjectNode();
        int count = patternValue.has(request.getReasonCode())
            ? patternValue.get(request.getReasonCode()).asInt()
            : 0;
        patternValue.put(request.getReasonCode(), count + 1);
        pattern.setPatternValue(patternValue);

        brandPatternRepository.save(pattern);
      } catch (Exception ex) {
        log.warn("Could not update M4 BrandPattern for brand: {}", ex.getMessage());
      }
    }

    log.info(
        "Feedback processed for campaign {}: creator {}, action {}, new context version {}",
        campaignId,
        creatorId,
        action,
        nextVersion);

    return RecommendationFeedbackResponse.builder()
        .campaignId(campaignId)
        .creatorId(creatorId)
        .action(action)
        .reasonCode(request.getReasonCode())
        .previousContextVersion(prevVersion)
        .newContextVersion(nextVersion)
        .totalExcludedCount(excludedArray.size())
        .message(
            action.equals("REJECT")
                ? "Đã loại trừ ứng viên khỏi các lượt gợi ý sau. Bối cảnh M3 tiến hóa lên v"
                    + nextVersion
                : "Đã ghi nhận phản hồi. Bối cảnh M3 cập nhật lên v" + nextVersion)
        .build();
  }

  private String buildQueryBrief(Campaign c) {
    StringBuilder sb = new StringBuilder();
    if (c.getName() != null)
      sb.append(c.getName()).append(". ");
    if (c.getProductService() != null)
      sb.append(c.getProductService()).append(". ");
    if (c.getObjective() != null)
      sb.append("Mục tiêu: ").append(c.getObjective()).append(". ");
    if (c.getNiches() != null && !c.getNiches().isEmpty()) {
      sb.append("Lĩnh vực: ").append(String.join(", ", c.getNiches())).append(". ");
    }
    if (c.getContentType() != null)
      sb.append("Hình thức: ").append(c.getContentType()).append(". ");
    return sb.toString().trim();
  }

  private String formatVectorForPgvector(List<Float> vector) {
    if (vector == null || vector.isEmpty()) {
      // Default zero vector for 768 dimensions
      return "[" + Collections.nCopies(768, "0.0").stream().collect(Collectors.joining(",")) + "]";
    }
    return "[" + vector.stream().map(Object::toString).collect(Collectors.joining(",")) + "]";
  }

  private double roundToTwoDecimals(double val) {
    return Math.round(val * 100.0) / 100.0;
  }

  private record ScoredCandidate(
      RecommendationCandidateProjection candidate, ScoreBreakdownDto breakdown) {
  }
}




    
