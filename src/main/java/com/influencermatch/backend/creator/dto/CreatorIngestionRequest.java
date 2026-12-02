package com.influencermatch.backend.creator.dto;

import java.math.BigDecimal;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class CreatorIngestionRequest {
  private String contractVersion;
  private String engagementRateUnit;
  private String platform;
  private String externalId;
  private String userName;
  private String displayName;
  @com.fasterxml.jackson.annotation.JsonAlias("avatar_url")
  private String avatarUrl;
  private String creatorType;
  private String location;
  private String profileUrl;

  // Metrics
  private Long followers;
  private Long previousFollowers;
  private Long followerChange7d;
  private BigDecimal followerGrowthRate;
  private BigDecimal avgViews;
  private BigDecimal avgLikes;
  private BigDecimal avgComments;
  private BigDecimal avgShares;
  // Decimal ratio: 5.2% is 0.052. Crawler percentages are converted before ingestion.
  private BigDecimal engagementRate;
  private BigDecimal estimatedFeeMin;
  private BigDecimal estimatedFeeMax;
  private BigDecimal actualFee;

  // Additional data
  private String niche;
  private String contentSummary;
  private String bio;
  private String contact;
  private String category;

  private String freshnessStatus;
  private BigDecimal dataConfidence;
  
  private List<PostDto> recentPosts;
  private List<Float> embedding;

  // Identity & Provenance
  private Boolean isStableExternalId;
  private String crawlRunId;
  private java.time.LocalDateTime observedAt;
  private List<String> bioCrossLinks;
}
