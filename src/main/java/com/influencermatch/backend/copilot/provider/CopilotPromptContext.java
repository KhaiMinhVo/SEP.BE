package com.influencermatch.backend.copilot.provider;

import com.influencermatch.backend.copilot.dto.CopilotConversationTurn;
import com.influencermatch.backend.copilot.dto.CopilotFactDto;
import java.util.List;

public record CopilotPromptContext(
    String domainInstructions,
    String question,
    String locale,
    List<CopilotFactDto> facts,
    List<String> limitations,
    List<CopilotConversationTurn> boundedConversation) {}
