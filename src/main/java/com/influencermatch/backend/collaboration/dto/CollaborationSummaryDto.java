package com.influencermatch.backend.collaboration.dto;

import com.influencermatch.backend.collaboration.enums.CollaborationStatus;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

public record CollaborationSummaryDto(
    UUID id,
    UUID campaignId,
    UUID relationshipId,
    UUID creatorId,
    String creatorName,
    String platform,
    String avatarUrl,
    BigDecimal agreedFee,
    String currency,
    CollaborationStatus status,
    String publishedContentUrl,
    String note,
    LocalDateTime startAt,
    LocalDateTime completedAt,
    LocalDateTime updatedAt,
    boolean hasOutcome,
    boolean hasReview,
    java.util.List<CollaborationChannelDto> channels,
    String contractStatus) {
  public CollaborationSummaryDto(
      UUID id,
      UUID campaignId,
      UUID relationshipId,
      UUID creatorId,
      String creatorName,
      String platform,
      String avatarUrl,
      BigDecimal agreedFee,
      String currency,
      CollaborationStatus status,
      String publishedContentUrl,
      String note,
      LocalDateTime startAt,
      LocalDateTime completedAt,
      LocalDateTime updatedAt,
      boolean hasOutcome,
      boolean hasReview) {
    this(
        id,
        campaignId,
        relationshipId,
        creatorId,
        creatorName,
        platform,
        avatarUrl,
        agreedFee,
        currency,
        status,
        publishedContentUrl,
        note,
        startAt,
        completedAt,
        updatedAt,
        hasOutcome,
        hasReview,
        java.util.List.of(), null);
  }
}
