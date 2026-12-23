package com.influencermatch.backend.copilot.provider;

import com.influencermatch.backend.copilot.dto.CopilotSectionDto;
import java.util.List;

public record CopilotProviderResult(
    boolean available,
    String answer,
    List<CopilotSectionDto> sections,
    List<String> limitations,
    List<String> suggestedQuestions,
    long latencyMs,
    String failureReason) {

  public static CopilotProviderResult success(
      String answer,
      List<CopilotSectionDto> sections,
      List<String> limitations,
      List<String> suggestedQuestions,
      long latencyMs) {
    return new CopilotProviderResult(
        true,
        answer,
        sections == null ? List.of() : sections,
        limitations == null ? List.of() : limitations,
        suggestedQuestions == null ? List.of() : suggestedQuestions,
        latencyMs,
        null);
  }

  public static CopilotProviderResult unavailable(long latencyMs, String failureReason) {
    return new CopilotProviderResult(false, null, List.of(), List.of(), List.of(), latencyMs, failureReason);
  }
}
