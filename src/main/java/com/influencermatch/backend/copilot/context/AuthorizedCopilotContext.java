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
    AuthenticatedActor actor) {}
