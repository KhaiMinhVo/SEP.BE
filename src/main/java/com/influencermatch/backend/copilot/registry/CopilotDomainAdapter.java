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

  default CopilotIntent resolveIntent(String sanitizedQuestion) {
    return CopilotIntent.GENERAL_INQUIRY;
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
