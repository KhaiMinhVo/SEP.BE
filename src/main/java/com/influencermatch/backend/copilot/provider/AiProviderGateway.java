package com.influencermatch.backend.copilot.provider;

import java.time.Duration;

public interface AiProviderGateway {

  String providerName();

  boolean isConfigured();

  CopilotProviderResult generate(CopilotPromptContext promptContext, Duration timeout);
}
