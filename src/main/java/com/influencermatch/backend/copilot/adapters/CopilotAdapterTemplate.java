package com.influencermatch.backend.copilot.adapters;

import com.influencermatch.backend.copilot.context.AuthenticatedActor;
import com.influencermatch.backend.copilot.context.AuthorizedCopilotContext;
import com.influencermatch.backend.copilot.context.CopilotIntent;
import com.influencermatch.backend.copilot.core.CopilotDomain;
import com.influencermatch.backend.copilot.core.CopilotMode;
import com.influencermatch.backend.copilot.core.CopilotStatus;
import com.influencermatch.backend.copilot.dto.CopilotChatResponse;
import com.influencermatch.backend.copilot.dto.CopilotContextRequest;
import com.influencermatch.backend.copilot.dto.CopilotConversationTurn;
import com.influencermatch.backend.copilot.dto.CopilotFactDto;
import com.influencermatch.backend.copilot.dto.CopilotSectionDto;
import com.influencermatch.backend.copilot.provider.CopilotPromptContext;
import com.influencermatch.backend.copilot.registry.CopilotDomainAdapter;
import com.influencermatch.backend.copilot.registry.CopilotDomainMetadata;
import com.influencermatch.backend.copilot.registry.CopilotEvidence;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * Copy-ready template for workflow owners implementing new Copilot domain adapters.
 *
 * <p>To activate a new adapter:
 * 1. Copy this class into your assigned package:
 *    - adapters/marketing/ (Vy)
 *    - adapters/commercial/ (Khải)
 *    - adapters/collaboration/ (Văn)
 *    - adapters/dataops/ (Ngọc)
 *    - adapters/account/ (Ngọc)
 * 2. Annotate the class with {@code @Component} so {@code CopilotDomainRegistry} discovers it.
 * 3. Inject your authorized read-only business services and implement the methods below.
 * 4. Do NOT modify CopilotController, CopilotService, or GeminiAiProviderGateway.
 */
public abstract class CopilotAdapterTemplate implements CopilotDomainAdapter {

  @Override
  public CopilotDomain domain() {
    return CopilotDomain.UNSUPPORTED; // Replace with your CopilotDomain enum value
  }

  @Override
  public Set<String> supportedIntents() {
    return Set.of("GENERAL_INQUIRY");
  }

  @Override
  public CopilotDomainMetadata metadata() {
    return new CopilotDomainMetadata(
        domain(),
        "WF-XX",
        "Owner",
        true,
        "Tên phân hệ",
        "Domain Name",
        "Câu chào tiếng Việt",
        "English welcome message",
        List.of("Câu hỏi gợi ý 1"),
        List.of("Suggested question 1"));
  }

  @Override
  public AuthorizedCopilotContext resolveContext(
      AuthenticatedActor actor,
      CopilotContextRequest request,
      String workflow,
      String locale) {
    // Enforce RBAC, role checks, and ownership validation here before returning context.
    return new AuthorizedCopilotContext(
        domain().name() + ":" + actor.userId(),
        domain(),
        workflow,
        request != null ? request.campaignId() : null,
        request != null ? request.entityType() : null,
        request != null ? request.entityId() : null,
        request != null ? request.recommendationRunId() : null,
        locale,
        actor);
  }

  @Override
  public CopilotEvidence collectEvidence(AuthorizedCopilotContext context, CopilotIntent intent) {
    String now = Instant.now().toString();
    return CopilotEvidence.available(
        context,
        intent,
        List.of(),
        List.of("Read-only scope"),
        List.of(),
        now);
  }

  @Override
  public CopilotPromptContext buildPromptContext(
      CopilotEvidence evidence,
      String sanitizedQuestion,
      List<CopilotConversationTurn> boundedConversation) {
    return new CopilotPromptContext(
        "Domain-specific grounding instructions.",
        sanitizedQuestion,
        evidence.context().locale(),
        evidence.facts(),
        evidence.limitations(),
        boundedConversation);
  }

  @Override
  public CopilotChatResponse buildFallback(
      String requestId,
      CopilotEvidence evidence,
      String sanitizedQuestion) {
    String answer = "Deterministic summary based on verified facts.";
    return new CopilotChatResponse(
        requestId,
        evidence.context().contextKey(),
        domain().name(),
        CopilotMode.DETERMINISTIC,
        CopilotStatus.SUCCESS,
        answer,
        List.of(
            CopilotSectionDto.text("Summary", answer),
            CopilotSectionDto.facts("Verified facts", evidence.facts().stream().map(CopilotFactDto::id).toList())),
        evidence.facts(),
        evidence.limitations(),
        metadata().suggestedQuestionsVi(),
        evidence.allowedActions(),
        evidence.asOf());
  }
}
