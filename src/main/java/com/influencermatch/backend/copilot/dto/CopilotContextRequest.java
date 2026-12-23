package com.influencermatch.backend.copilot.dto;

import java.util.UUID;

public record CopilotContextRequest(
    UUID campaignId,
    String entityType,
    String entityId,
    UUID recommendationRunId,
    java.util.List<UUID> selectedDealIds) {
  public CopilotContextRequest(UUID campaignId,String entityType,String entityId,UUID recommendationRunId) {
    this(campaignId,entityType,entityId,recommendationRunId,java.util.List.of());
  }
}
