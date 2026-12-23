package com.influencermatch.backend.creator.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

public interface CreatorListingProjection {
  UUID getId();
  Long getFollowers();
  BigDecimal getAvgViews();
  BigDecimal getAvgLikes();
  BigDecimal getAvgComments();
  BigDecimal getAvgShares();
  String getNiche();
  String getCategory();
  String getCreatorType();
  BigDecimal getEngagementRate();
  String getFreshnessStatus();
  LocalDateTime getCollectedAt();
  LocalDateTime getObservedAt();
  UUID getCreatorId();
  String getUserName();
  String getDisplayName();
  String getPlatform();
  String getAvatarUrl();
  String getProfileUrl();
  String getSourceType();
  Boolean getVerifiedByInfluencerMatch();
  LocalDateTime getAuthorizedAt();

  record Item(
      UUID id,
      Long followers,
      BigDecimal avgViews,
      BigDecimal avgLikes,
      BigDecimal avgComments,
      BigDecimal avgShares,
      String niche,
      String category,
      String creatorType,
      BigDecimal engagementRate,
      String freshnessStatus,
      LocalDateTime collectedAt,
      LocalDateTime observedAt,
      UUID creatorId,
      String userName,
      String displayName,
      String platform,
      String avatarUrl,
      String profileUrl,
      String sourceType,
      boolean verifiedByInfluencerMatch,
      LocalDateTime authorizedAt) {

    public static Item from(CreatorListingProjection row) {
      return new Item(
          row.getId(),
          row.getFollowers(),
          row.getAvgViews(),
          row.getAvgLikes(),
          row.getAvgComments(),
          row.getAvgShares(),
          row.getNiche(),
          row.getCategory(),
          row.getCreatorType(),
          row.getEngagementRate(),
          row.getFreshnessStatus(),
          row.getCollectedAt(),
          row.getObservedAt(),
          row.getCreatorId(),
          row.getUserName(),
          row.getDisplayName(),
          row.getPlatform(),
          row.getAvatarUrl(),
          row.getProfileUrl(),
          row.getSourceType(),
          Boolean.TRUE.equals(row.getVerifiedByInfluencerMatch()),
          row.getAuthorizedAt());
    }
  }
}
