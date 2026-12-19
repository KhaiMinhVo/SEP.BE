package com.influencermatch.backend.copilot.dto;

import com.influencermatch.backend.copilot.core.CopilotMode;
import com.influencermatch.backend.copilot.core.CopilotStatus;
import java.util.List;

public record CopilotChatResponse(
    String requestId,
    String contextKey,
    String domain,
    CopilotMode mode,
    CopilotStatus status,
    String answer,
    List<CopilotSectionDto> sections,
    List<CopilotFactDto> facts,
    List<String> limitations,
    List<String> suggestedQuestions,
    List<CopilotActionDto> actions,
    String asOf) {}
