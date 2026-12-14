package com.influencermatch.backend.creator.service;

import com.influencermatch.backend.creator.dto.*;
import com.influencermatch.backend.creator.dto.CreatorIngestionRequest;
import com.influencermatch.backend.creator.dto.CreatorIngestionResponse;
import com.influencermatch.backend.creator.enums.*;
import com.influencermatch.backend.creator.model.*;
import com.influencermatch.backend.creator.repository.*;
import com.influencermatch.backend.relationship.service.ShortlistNotificationService;
import com.influencermatch.backend.discovery.service.CreatorDiscoveryContract;
import com.influencermatch.backend.exception.BadRequestException;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
public class CreatorIngestionService {

  public static final int MAX_RECENT_POSTS = CreatorDiscoveryContract.DEFINITION.maxRecentPosts();

  private final CreatorRepository creatorRepository;
  private final PublicCreatorMetricRepository metricRepository;
  private final PostRepository postRepository;
  private final jakarta.persistence.EntityManager entityManager;
  private final ShortlistNotificationService shortlistNotificationService;

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  private com.influencermatch.backend.storage.CloudinaryStorageService cloudinaryStorageService;

  @Autowired private org.springframework.context.ApplicationEventPublisher shortlistEvents;

  @Autowired
  public CreatorIngestionService(
      CreatorRepository creatorRepository,
      PublicCreatorMetricRepository metricRepository,
      PostRepository postRepository,
      jakarta.persistence.EntityManager entityManager,
      @Autowired(required = false) ShortlistNotificationService shortlistNotificationService) {
    this.creatorRepository = creatorRepository;
    this.metricRepository = metricRepository;
    this.postRepository = postRepository;
    this.entityManager = entityManager;
    this.shortlistNotificationService = shortlistNotificationService;
  }

  public CreatorIngestionService(
      CreatorRepository creatorRepository,
      PublicCreatorMetricRepository metricRepository,
      PostRepository postRepository,
      jakarta.persistence.EntityManager entityManager) {
    this(creatorRepository, metricRepository, postRepository, entityManager, null);
  }

  @Transactional
  @org.springframework.security.access.prepost.PreAuthorize(
      "hasAuthority('SERVICE_INGEST_CREATOR')")
  public CreatorIngestionResponse ingestCreatorData(CreatorIngestionRequest originalRequest) {
    var request = normalizeRequest(originalRequest);
    // 0. Data Quality Gatekeeper: Chỉ tiếp nhận KOL hoặc KOC
    String type = request.getCreatorType();
    if (type == null || !CreatorDiscoveryContract.DEFINITION.acceptedCreatorTypes().contains(type)) {
      return CreatorIngestionResponse.builder()
          .status("REJECTED")
          .message("Rejected: Only KOL or KOC accounts are accepted for market discovery.")
          .build();
    }

    // 1. Advisory Lock to prevent concurrent ingestion of the exact same account
    if ("TIKTOK".equalsIgnoreCase(request.getPlatform())) {
      creatorRepository.acquireIdentityLock(
          com.influencermatch.backend.creator.tiktok.TikTokUsernames.MATCH_LOCK);
    }
    creatorRepository.acquireIdentityLock(request.getPlatform() + ":" + request.getExternalId());

    // 2. Find existing creator or create new one
    Creator creator =
        creatorRepository
            .findLockedByPlatformAndExternalId(request.getPlatform(), request.getExternalId())
            .orElseGet(
                () -> {
                  if ("TIKTOK".equalsIgnoreCase(request.getPlatform())) {
                    var username = com.influencermatch.backend.creator.tiktok.TikTokUsernames.normalize(request.getUserName());
                    if (!username.isBlank() && !creatorRepository.findTikTokByNormalizedUsername(username).isEmpty()) {
                      throw new com.influencermatch.backend.exception.ConflictException(
                          com.influencermatch.backend.exception.ErrorCode.CREATOR_IDENTITY_CONFLICT,
                          "TikTok username already has a different external ID. Review both identities before creating another profile.");
                    }
                  }
                  return Creator.builder()
                        .master(null)
                        .sourceType(CreatorSourceType.PUBLIC)
                        .platform(request.getPlatform())
                        .externalId(request.getExternalId())
                        .isStableId(
                            request.getIsStableExternalId() != null
                                ? request.getIsStableExternalId()
                                : true)
                        .build();
                });

    // Refresh existing records even after followers fall; discovery applies the same admission floor.
    if (creator.getId() == null && (request.getFollowers() == null
        || request.getFollowers() < CreatorDiscoveryContract.DEFINITION.minFollowers())) {
      return CreatorIngestionResponse.builder().status("REJECTED")
          .message(String.format(java.util.Locale.US, "Rejected: Minimum %,d followers required for market discovery.",
              CreatorDiscoveryContract.DEFINITION.minFollowers())).build();
    }

    boolean existingCreator = creator.getId() != null;
    if (existingCreator) {
      entityManager.refresh(creator);
      // A retry with the same crawl run must acknowledge the committed metric before
      // repeating slow remote avatar/thumbnail uploads or changing public fields.
      if (request.getCrawlRunId() != null
          && metricRepository.existsByCreatorIdAndCrawlRunId(creator.getId(), request.getCrawlRunId())) {
        var existingMetric = metricRepository.findByCreatorId(creator.getId()).orElse(null);
        return CreatorIngestionResponse.builder()
            .creatorId(creator.getId())
            .metricId(existingMetric != null ? existingMetric.getId() : null)
            .status("SKIPPED")
            .operation("UNCHANGED")
            .freshnessStatus(existingMetric != null && existingMetric.getFreshnessStatus() != null
                ? existingMetric.getFreshnessStatus().name() : null)
            .message("Snapshot already recorded for crawlRunId: " + request.getCrawlRunId())
            .build();
      }
      if (request.getIsStableExternalId() != null) {
        creator.setIsStableId(request.getIsStableExternalId());
      }
    }

    // Only public core fields are writable by ingestion; ownership and rates are not accepted.
    creator.setUserName(request.getUserName() == null ? null
        : request.getUserName().trim().replaceFirst("^@+", "").trim());
    if (request.getDisplayName() != null) {
      creator.setDisplayName(request.getDisplayName());
    }
    if (request.getAvatarUrl() != null) {
      applyCreatorAvatar(creator, request.getAvatarUrl());
    }
    if (request.getLocation() != null) {
      creator.setLocation(request.getLocation());
    }
    if (request.getProfileUrl() != null) {
      creator.setProfileUrl(request.getProfileUrl());
    }

    final Creator savedCreator = creatorRepository.save(creator);

    // Parse Freshness Status
    MetricDataStatus status = MetricDataStatus.FRESH;
    if (request.getFreshnessStatus() != null) {
      try {
        status = MetricDataStatus.valueOf(request.getFreshnessStatus().toUpperCase());
      } catch (IllegalArgumentException e) {
        // Default to FRESH if invalid
      }
    }

    // Upsert metric: update existing metric if found, otherwise create new one
    PublicCreatorMetric metric =
        metricRepository
            .findByCreatorId(savedCreator.getId())
            .orElseGet(() -> PublicCreatorMetric.builder().creator(savedCreator).build());

    // Tính toán độ tăng trưởng follower (Follower Growth Tracking)
    Long oldFollowers = metric.getFollowers();
    Long newFollowers = request.getFollowers();
    if (oldFollowers != null && newFollowers != null && oldFollowers > 0) {
      long delta = newFollowers - oldFollowers;
      metric.setPreviousFollowers(oldFollowers);
      metric.setFollowerChange7d(delta);
      double growth = ((double) delta / oldFollowers) * 100.0;
      metric.setFollowerGrowthRate(java.math.BigDecimal.valueOf(growth).setScale(2, java.math.RoundingMode.HALF_UP));
    } else if (request.getFollowerChange7d() != null) {
      metric.setPreviousFollowers(request.getPreviousFollowers());
      metric.setFollowerChange7d(request.getFollowerChange7d());
      metric.setFollowerGrowthRate(request.getFollowerGrowthRate());
    } else if (metric.getFollowers() == null && newFollowers != null) {
      metric.setPreviousFollowers(newFollowers);
      metric.setFollowerChange7d(0L);
      metric.setFollowerGrowthRate(java.math.BigDecimal.ZERO);
    }

    metric.setFollowers(request.getFollowers());
    metric.setAvgViews(request.getAvgViews());
    metric.setAvgLikes(request.getAvgLikes());
    metric.setAvgComments(request.getAvgComments());
    metric.setAvgShares(request.getAvgShares());
    metric.setEngagementRate(request.getEngagementRate());
    // A manager-approved niche takes precedence over subsequent crawler output.
    if (metric.getQualityReviewedAt() == null) {
      var classification = CreatorDiscoveryContract.classify(request.getCategory(), request.getNiche());
      metric.setNiche(classification.niche());
      metric.setCategory(classification.category());
    }
    metric.setContentSummary(request.getContentSummary());
    metric.setBio(request.getBio() == null ? null : request.getBio().trim());
    // Activity assessment compares crawler evidence in UTC, independent of the server timezone.
    var collectedAt = LocalDateTime.now(java.time.ZoneOffset.UTC)
        .truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    metric.setCollectedAt(collectedAt);
    metric.setCrawlRunId(request.getCrawlRunId());
    metric.setObservedAt(
        request.getObservedAt() != null ? request.getObservedAt() : collectedAt);
    if (metric.getQualityReviewedAt() == null) {
      metric.setCreatorType(request.getCreatorType());
    }
    metric.setFreshnessStatus(status);
    metric.setDataConfidence(request.getDataConfidence());
    metric.setContact(request.getContact());
    // Fee Benchmark (Declarative fallback if crawler didn't supply)
    if (request.getEstimatedFeeMin() != null && request.getEstimatedFeeMax() != null) {
      metric.setEstimatedFeeMin(request.getEstimatedFeeMin());
      metric.setEstimatedFeeMax(request.getEstimatedFeeMax());
    } else {
      FollowerFeeTier feeTier = FollowerFeeTier.fromFollowers(request.getFollowers());
      metric.setEstimatedFeeMin(feeTier.getMinFee());
      metric.setEstimatedFeeMax(feeTier.getMaxFee());
    }
    if (request.getActualFee() != null) {
      metric.setActualFee(request.getActualFee());
    }

    metric = metricRepository.save(metric);

    if (request.getRecentPosts() != null && !request.getRecentPosts().isEmpty()) {
      var previousPosts = postRepository.findByCreatorId(savedCreator.getId()).stream()
          .collect(java.util.stream.Collectors.toMap(Post::getPlatformPostId, p -> p, (a, b) -> a));
      postRepository.deleteByCreatorId(savedCreator.getId());
      java.util.Set<String> seenPostIds = new java.util.HashSet<>();
      int count = 0;
      for (PostDto dto : request.getRecentPosts()) {
        if (dto == null) continue;
        String pid = dto.getPlatformPostId() != null ? dto.getPlatformPostId().trim() : "";
        if (!pid.isEmpty()) {
          if (seenPostIds.contains(pid)) {
            continue; // Chống trùng lặp theo platformPostId trong cùng một snapshot
          }
          seenPostIds.add(pid);
        }
        Post post =
            Post.builder()
                .creator(savedCreator)
                .platformPostId(!pid.isEmpty() ? pid : UUID.randomUUID().toString())
                .postUrl(dto.getPostUrl())
                .caption(dto.getCaption())
                .views(dto.getViews())
                .likes(dto.getLikes())
                .comments(dto.getComments())
                .shares(dto.getShares())
                .postedAt(dto.getPostedAt())
                .build();
        var previous = previousPosts.get(pid);
        if (previous != null) {
          post.setThumbnailUrl(previous.getThumbnailUrl());
          post.setThumbnailStorageKey(previous.getThumbnailStorageKey());
          post.setThumbnailMimeType(previous.getThumbnailMimeType());
          post.setThumbnailSizeBytes(previous.getThumbnailSizeBytes());
          post.setThumbnailUpdatedAt(previous.getThumbnailUpdatedAt());
        }
        if (dto.getThumbnailUrl() != null && !dto.getThumbnailUrl().isBlank()
            && !dto.getThumbnailUrl().equals(post.getThumbnailUrl()) && cloudinaryStorageService != null) {
          cloudinaryStorageService.uploadFromUrl(dto.getThumbnailUrl(),
              com.influencermatch.backend.storage.CloudinaryStorageService.FOLDER_POST_THUMBNAIL, pid)
              .ifPresent(media -> {
                post.setThumbnailUrl(media.url());
                post.setThumbnailStorageKey(media.storageKey());
                post.setThumbnailMimeType(media.mimeType());
                post.setThumbnailSizeBytes(media.sizeBytes());
                post.setThumbnailUpdatedAt(media.updatedAt());
              });
        }
        postRepository.save(post);
        count++;
        if (count >= MAX_RECENT_POSTS) {
          break; // Tuân thủ hợp đồng snapshot tối đa 3 bài hiện hành
        }
      }
    }

    if (request.getEmbedding() != null && !request.getEmbedding().isEmpty()) {
      creatorRepository.updateEmbedding(savedCreator.getId(), request.getEmbedding().toString());
    }

    if (shortlistEvents != null) {
      var event =
          com.influencermatch.backend.relationship.dto.ShortlistCrawlEvent.builder()
              .eventType("CRAWL_COMPLETED")
              .creatorId(savedCreator.getId())
              .platform(savedCreator.getPlatform())
              .userName(savedCreator.getUserName())
              .creatorName(savedCreator.getDisplayName())
              .avatarUrl(savedCreator.getAvatarUrl())
              .metricId(metric.getId())
              .collectedAt(metric.getCollectedAt())
              .followers(metric.getFollowers())
              .avgViews(metric.getAvgViews())
              .avgLikes(metric.getAvgLikes())
              .avgComments(metric.getAvgComments())
              .avgShares(metric.getAvgShares())
              .engagementRate(metric.getEngagementRate())
              .message("Public metric update committed")
              .timestamp(metric.getCollectedAt())
              .build();
      shortlistEvents.publishEvent(
          new com.influencermatch.backend.relationship.service.ShortlistRefreshEvents.Completed(
              event));
    }

    return CreatorIngestionResponse.builder()
        .creatorId(savedCreator.getId())
        .metricId(metric.getId())
        .operation(existingCreator ? "UPDATED" : "CREATED")
        .freshnessStatus(metric.getFreshnessStatus().name())
        .status("REJECTED".equals(metric.getCreatorType()) || "BRAND".equals(metric.getCreatorType()) ? "REJECTED" : "SUCCESS")
        .message("REJECTED".equals(metric.getCreatorType()) || "BRAND".equals(metric.getCreatorType())
            ? "Creator remains excluded by manager review" : "Creator data ingested successfully")
        .build();
  }

  private CreatorIngestionRequest normalizeRequest(CreatorIngestionRequest request) {
    if (request == null) throw new BadRequestException("Creator payload is required");
    // Work on a copy: unit normalization must be idempotent for callers retrying the same object.
    var normalized = request.toBuilder().build();
    var contract = CreatorDiscoveryContract.DEFINITION;
    if (normalized.getContractVersion() != null && !contract.version().equals(normalized.getContractVersion()))
      throw new BadRequestException("Unsupported creator contract version");
    String unit = normalized.getEngagementRateUnit();
    if (unit != null && !"RATIO".equals(unit) && !"PERCENT".equals(unit))
      throw new BadRequestException("engagementRateUnit must be RATIO or PERCENT");
    if (normalized.getContractVersion() != null && unit == null)
      throw new BadRequestException("engagementRateUnit is required for versioned payloads");
    if (normalized.getContractVersion() != null && normalized.getRecentPosts() != null
        && normalized.getRecentPosts().size() > contract.maxRecentPosts())
      throw new BadRequestException("Versioned creator snapshots accept at most three recent posts");
    if ("PERCENT".equals(unit) && normalized.getEngagementRate() != null)
      normalized.setEngagementRate(normalized.getEngagementRate().movePointLeft(2));
    if (normalized.getFollowers() != null && normalized.getFollowers() > 0
        && normalized.getAvgLikes() != null && normalized.getAvgComments() != null && normalized.getAvgShares() != null) {
      var observedRatio = normalized.getAvgLikes().add(normalized.getAvgComments()).add(normalized.getAvgShares())
          .divide(java.math.BigDecimal.valueOf(normalized.getFollowers()), java.math.MathContext.DECIMAL128);
      // Old workers omitted units. Recompute from counts instead of guessing by magnitude.
      if (unit == null && normalized.getCrawlRunId() != null) normalized.setEngagementRate(observedRatio);
      else if (normalized.getContractVersion() != null && normalized.getEngagementRate() != null
          && normalized.getEngagementRate().subtract(observedRatio).abs().compareTo(new java.math.BigDecimal("0.0001")) > 0)
        throw new BadRequestException("engagementRate does not match the declared unit and observed metrics");
    }
    if (normalized.getEngagementRate() != null && normalized.getEngagementRate().signum() < 0)
      throw new BadRequestException("engagementRate cannot be negative");
    if (normalized.getDataConfidence() != null && (normalized.getDataConfidence().signum() < 0
        || normalized.getDataConfidence().compareTo(java.math.BigDecimal.ONE) > 0))
      throw new BadRequestException("dataConfidence must be between 0 and 1");
    var vector = normalized.getEmbedding();
    if (vector != null && !vector.isEmpty() && (vector.size() != contract.embeddingDimensions()
        || vector.stream().anyMatch(v -> v == null || !Float.isFinite(v))))
      throw new BadRequestException("Creator embedding must contain 768 finite values");
    if (normalized.getFreshnessStatus() != null) {
      try {
        normalized.setFreshnessStatus(MetricDataStatus.valueOf(
            normalized.getFreshnessStatus().trim().toUpperCase(java.util.Locale.ROOT)).name());
      } catch (IllegalArgumentException invalid) {
        throw new BadRequestException("Unknown freshnessStatus");
      }
    }
    if (normalized.getPlatform() != null) normalized.setPlatform(normalized.getPlatform().trim().toUpperCase(java.util.Locale.ROOT));
    if (normalized.getCreatorType() != null) normalized.setCreatorType(normalized.getCreatorType().trim().toUpperCase(java.util.Locale.ROOT));
    return normalized;
  }

  private void applyCreatorAvatar(Creator creator, String rawAvatarUrl) {
    if (rawAvatarUrl == null || rawAvatarUrl.isBlank()) return;
    String candidate = rawAvatarUrl.trim();
    try {
      var uri = java.net.URI.create(candidate);
      if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
          || uri.getHost() == null || uri.getUserInfo() != null || candidate.length() > 2048) return;
    } catch (IllegalArgumentException invalid) {
      return;
    }
    if (candidate.equals(creator.getAvatarUrl()) && creator.getAvatarStorageKey() != null) return;
    if (cloudinaryStorageService != null && cloudinaryStorageService.isConfigured()) {
      try {
        var uploaded = cloudinaryStorageService.uploadFromUrl(candidate,
            com.influencermatch.backend.storage.CloudinaryStorageService.FOLDER_CREATOR_AVATAR,
            creator.getUserName() != null ? creator.getUserName() : "creator");
        if (uploaded.isPresent()) {
          var stored = uploaded.get();
          creator.setAvatarUrl(stored.url());
          creator.setAvatarStorageKey(stored.storageKey());
          creator.setAvatarMimeType(stored.mimeType());
          creator.setAvatarSizeBytes(stored.sizeBytes());
          creator.setAvatarUpdatedAt(stored.updatedAt());
          return;
        }
      } catch (Exception failure) {
        log.warn("Avatar cloud sync failed; preserving the existing image for creator {}", creator.getId());
      }
    }
    // Nếu creator đã có ảnh lưu trên cloud vĩnh viễn, không ghi đè bằng link TikTok tạm
    if (creator.getAvatarStorageKey() != null && !creator.getAvatarStorageKey().isBlank()) {
      return;
    }
    // Chưa có trên cloud -> luôn cập nhật link tươi mới từ crawler như cũ
    creator.setAvatarUrl(candidate);
    creator.setAvatarStorageKey(null);
    creator.setAvatarMimeType(null);
    creator.setAvatarSizeBytes(null);
    creator.setAvatarUpdatedAt(null);
  }
}
