package com.influencermatch.backend.copilot.core;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Configurable Match Assistant cost, token, concurrency, and cache limits.
 */
@Component
@ConfigurationProperties(prefix = "copilot.assistant")
@Getter
@Setter
public class CopilotAssistantProperties {

  /** Approximate input token budget per provider call (~4 chars/token). */
  private int inputTokenBudget = 2000;

  /** Maximum output tokens requested from Gemini per Assistant call. */
  private int outputTokenBudget = 500;

  /** Maximum recent user/assistant exchanges sent to Gemini (2 exchanges = 4 turns). */
  private int maxConversationExchanges = 2;

  /** Maximum Gemini calls per minute per user. */
  private int maxAiCallsPerMinutePerUser = 3;

  /** Initial daily Gemini call limit per user. */
  private int maxDailyAiCallsPerUser = 10;

  /** Maximum concurrent in-flight Gemini calls per user. */
  private int maxConcurrentAiPerUser = 1;

  /** Global daily Gemini call cap across the Assistant instance. */
  private int globalDailyAiCalls = 100;

  /** TTL in seconds for safe in-memory AI response caching. */
  private int cacheTtlSeconds = 180;

  /** Provider request timeout in seconds. */
  private int providerTimeoutSeconds = 12;
}
