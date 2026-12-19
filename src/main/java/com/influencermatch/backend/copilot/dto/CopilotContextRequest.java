package com.influencermatch.backend.copilot.dto;

import java.util.UUID;

public record CopilotContextRequest(
    UUID campaignId,
    String entityType,
    String entityId,
    UUID recommendationRunId) {}
