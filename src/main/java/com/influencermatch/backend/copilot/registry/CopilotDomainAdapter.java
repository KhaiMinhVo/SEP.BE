package com.influencermatch.backend.copilot.registry;

import com.influencermatch.backend.copilot.context.AuthenticatedActor;
import com.influencermatch.backend.copilot.context.AuthorizedCopilotContext;
import com.influencermatch.backend.copilot.context.CopilotIntent;
import com.influencermatch.backend.copilot.core.CopilotDomain;
import com.influencermatch.backend.copilot.dto.CopilotChatResponse;
import com.influencermatch.backend.copilot.dto.CopilotContextRequest;
import com.influencermatch.backend.copilot.dto.CopilotConversationTurn;
import com.influencermatch.backend.copilot.provider.CopilotPromptContext;
import java.util.List;
import java.util.Set;

public interface CopilotDomainAdapter {

  CopilotDomain domain();

  Set<String> supportedIntents();

  CopilotDomainMetadata metadata();

  AuthorizedCopilotContext resolveContext(
      AuthenticatedActor actor,
      CopilotContextRequest request,
      String workflow,
      String locale);

  default String contextualize(String question, List<CopilotConversationTurn> history) {
    return question;
  }

  default CopilotIntent resolveIntent(String sanitizedQuestion) {
    return CopilotIntent.GENERAL_INQUIRY;
  }

  default boolean canAnswerDeterministically(CopilotEvidence evidence, String sanitizedQuestion) {
    return false;
  }

  /** Optional domain-owned response for calculations that must not be delegated to a model. */
  default java.util.Optional<CopilotChatResponse> localAnswer(
      String requestId, AuthorizedCopilotContext context, CopilotIntent intent, String question) {
    return java.util.Optional.empty();
  }

  default CopilotChatResponse verifyAnswer(CopilotChatResponse response, CopilotEvidence evidence) {
    return response;
  }

  CopilotEvidence collectEvidence(AuthorizedCopilotContext context, CopilotIntent intent);

  CopilotPromptContext buildPromptContext(
      CopilotEvidence evidence,
      String sanitizedQuestion,
      List<CopilotConversationTurn> boundedConversation);

  CopilotChatResponse buildFallback(
      String requestId,
      CopilotEvidence evidence,
      String sanitizedQuestion);
}
