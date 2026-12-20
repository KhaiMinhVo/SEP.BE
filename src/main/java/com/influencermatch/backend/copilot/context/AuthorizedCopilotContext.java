package com.influencermatch.backend.copilot.context;

import com.influencermatch.backend.copilot.core.CopilotDomain;
import java.util.UUID;

public record AuthorizedCopilotContext(
    String contextKey,
    CopilotDomain domain,
    String workflow,
    UUID campaignId,
    String entityType,
    String entityId,
    UUID recommendationRunId,
    String locale,
    AuthenticatedActor actor,
    java.util.List<UUID> selectedDealIds) {
  public AuthorizedCopilotContext(String key,CopilotDomain domain,String workflow,UUID campaignId,
      String type,String entityId,UUID runId,String locale,AuthenticatedActor actor) {
    this(key,domain,workflow,campaignId,type,entityId,runId,locale,actor,java.util.List.of());
  }
}
