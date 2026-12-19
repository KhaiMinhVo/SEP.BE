package com.influencermatch.backend.copilot.registry;

import com.influencermatch.backend.copilot.core.CopilotDomain;
import java.util.List;

public record CopilotDomainMetadata(
    CopilotDomain domain,
    String workflow,
    String owner,
    boolean implemented,
    String displayNameVi,
    String displayNameEn,
    String welcomeVi,
    String welcomeEn,
    List<String> suggestedQuestionsVi,
    List<String> suggestedQuestionsEn) {}
