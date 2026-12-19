package com.influencermatch.backend.creator.dto;

import java.time.Instant;
import java.util.UUID;

public record CreatorCollectionRequestResponse(
    UUID requestId,
    UUID campaignId,
    UUID creatorId,
    String platform,
    String username,
    String status,
    String taskId,
    boolean addedToCampaign,
    int campaignLimit,
    long campaignUsed,
    Instant requestedAt,
    String message) {}
