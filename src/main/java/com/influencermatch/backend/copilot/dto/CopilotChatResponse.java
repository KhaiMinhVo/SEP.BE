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
    String asOf,
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    DetailDisplay detailDisplay) {
  public enum DetailDisplay { COLLAPSED, EXPANDED, NONE }

  public CopilotChatResponse(String requestId, String contextKey, String domain, CopilotMode mode,
      CopilotStatus status, String answer, List<CopilotSectionDto> sections, List<CopilotFactDto> facts,
      List<String> limitations, List<String> suggestedQuestions, List<CopilotActionDto> actions, String asOf) {
    this(requestId, contextKey, domain, mode, status, answer, sections, facts, limitations,
        suggestedQuestions, actions, asOf, null);
  }
}
