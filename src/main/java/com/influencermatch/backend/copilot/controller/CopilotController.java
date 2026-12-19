package com.influencermatch.backend.copilot.controller;

import com.influencermatch.backend.common.BaseController;
import com.influencermatch.backend.common.dto.ApiResponse;
import com.influencermatch.backend.copilot.core.CopilotService;
import com.influencermatch.backend.copilot.dto.CopilotChatRequest;
import com.influencermatch.backend.copilot.dto.CopilotChatResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/copilot")
@RequiredArgsConstructor
@Tag(name = "AI Copilot", description = "Shared read-only AI Copilot Core endpoint")
@SecurityRequirement(name = "BearerAuth")
public class CopilotController extends BaseController {

  private final CopilotService copilotService;

  @PostMapping("/chat")
  @PreAuthorize("isAuthenticated()")
  @Operation(summary = "Ask the shared read-only Copilot for the current authorized workspace context")
  public ResponseEntity<ApiResponse<CopilotChatResponse>> chat(
      @Valid @RequestBody CopilotChatRequest request) {
    return ok(copilotService.chat(request));
  }
}
