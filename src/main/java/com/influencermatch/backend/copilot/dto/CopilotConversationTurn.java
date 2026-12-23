package com.influencermatch.backend.copilot.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CopilotConversationTurn(
    @NotBlank @Size(max = 20) String role,
    @NotBlank @Size(max = 2000) String content) {}
