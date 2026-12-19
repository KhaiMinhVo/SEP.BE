package com.influencermatch.backend.copilot.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

public record CopilotChatRequest(
    @NotBlank @Size(max = 100) String requestId,
    @NotBlank @Size(max = 64) String domain,
    @Size(max = 32) String workflow,
    @Valid CopilotContextRequest context,
    @NotBlank @Size(max = 2000) String question,
    @Size(max = 10) String locale,
    @Valid @Size(max = 20) List<CopilotConversationTurn> conversation) {}
