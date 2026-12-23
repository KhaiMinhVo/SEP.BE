package com.influencermatch.backend.collaboration.dto;

import com.influencermatch.backend.collaboration.enums.CollaborationPaymentStatus;
import com.influencermatch.backend.collaboration.enums.CollaborationStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record CollaborationOperationalItemDto(
    UUID id,
    UUID campaignId,
    String campaignName,
    String creatorName,
    String platform,
    CollaborationStatus status,
    CollaborationPaymentStatus paymentStatus,
    String managementMode,
    String contractStatus,
    boolean hasFinalContract,
    BigDecimal agreedFee,
    String currency,
    int totalDeliverables,
    int approvedDeliverables,
    int submittedDeliverables,
    int changesRequestedDeliverables,
    int exhaustedRevisionDeliverables,
    int overdueDeliverables,
    int dueSoonDeliverables,
    int earlyUnacknowledgedPublications,
    int pendingExitRequests,
    boolean hasOutcome,
    boolean hasAcceptance,
    Instant earliestDueAt,
    Instant updatedAt) {}
