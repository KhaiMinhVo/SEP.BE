package com.influencermatch.backend.copilot.registry;

import com.influencermatch.backend.copilot.context.AuthorizedCopilotContext;
import com.influencermatch.backend.copilot.context.CopilotIntent;
import com.influencermatch.backend.copilot.dto.CopilotActionDto;
import com.influencermatch.backend.copilot.dto.CopilotFactDto;
import java.util.List;

public record CopilotEvidence(
    AuthorizedCopilotContext context,
    CopilotIntent intent,
    boolean available,
    String unavailableReason,
    List<CopilotFactDto> facts,
    List<String> limitations,
    List<CopilotActionDto> allowedActions,
    String asOf) {

  public static CopilotEvidence available(
      AuthorizedCopilotContext context,
      CopilotIntent intent,
      List<CopilotFactDto> facts,
      List<String> limitations,
      List<CopilotActionDto> allowedActions,
      String asOf) {
    return new CopilotEvidence(
        context,
        intent,
        true,
        null,
        facts == null ? List.of() : List.copyOf(facts),
        limitations == null ? List.of() : List.copyOf(limitations),
        allowedActions == null ? List.of() : List.copyOf(allowedActions),
        asOf);
  }

  public static CopilotEvidence unavailable(
      AuthorizedCopilotContext context,
      CopilotIntent intent,
      String reason,
      List<String> limitations,
      List<CopilotActionDto> allowedActions,
      String asOf) {
    return new CopilotEvidence(
        context,
        intent,
        false,
        reason,
        List.of(),
        limitations == null ? List.of() : List.copyOf(limitations),
        allowedActions == null ? List.of() : List.copyOf(allowedActions),
        asOf);
  }
}
