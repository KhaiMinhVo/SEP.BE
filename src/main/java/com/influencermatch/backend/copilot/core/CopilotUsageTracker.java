package com.influencermatch.backend.copilot.core;

import com.influencermatch.backend.copilot.dto.CopilotChatResponse;
import com.influencermatch.backend.copilot.provider.CopilotPromptContext;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Single-instance in-memory AI cost controller, concurrency guard, token estimator, and safe cache.
 * Limitation: quotas and cache are scoped to a single JVM instance (not distributed across nodes).
 */
@Component
public class CopilotUsageTracker {

  private final CopilotAssistantProperties props;
  private final Clock clock;

  private final Map<UUID, Deque<Long>> aiMinuteWindows = new ConcurrentHashMap<>();
  private final Map<UUID, DailyCounter> userDailyCounters = new ConcurrentHashMap<>();
  private final Map<UUID, AtomicInteger> userConcurrentAi = new ConcurrentHashMap<>();
  private final Map<String, CachedEntry> responseCache = new ConcurrentHashMap<>();

  private volatile LocalDate globalDay;
  private final AtomicInteger globalDailyCount = new AtomicInteger(0);

  private final AtomicLong providerCallCount = new AtomicLong(0);
  private final AtomicLong estimatedInputTokens = new AtomicLong(0);
  private final AtomicLong estimatedOutputTokens = new AtomicLong(0);
  private final AtomicLong deterministicResponseCount = new AtomicLong(0);
  private final AtomicLong fallbackCount = new AtomicLong(0);
  private final AtomicLong quotaRejectionCount = new AtomicLong(0);
  private final AtomicLong cacheHitCount = new AtomicLong(0);

  @Autowired
  public CopilotUsageTracker(CopilotAssistantProperties props, Clock clock) {
    this.props = props;
    this.clock = clock;
    this.globalDay = LocalDate.now(clock.withZone(ZoneOffset.UTC));
  }

  public record UsageSnapshot(
      long providerCallCount,
      long estimatedInputTokens,
      long estimatedOutputTokens,
      long deterministicResponseCount,
      long fallbackCount,
      long quotaRejectionCount,
      long cacheHitCount) {}

  private record DailyCounter(LocalDate day, AtomicInteger count) {}

  private record CachedEntry(CopilotChatResponse response, long expiresAtMs) {}

  public enum AcquireResult {
    ALLOWED,
    MINUTE_LIMIT,
    DAILY_LIMIT,
    CONCURRENT_LIMIT,
    GLOBAL_DAILY_LIMIT,
    INPUT_BUDGET_EXCEEDED
  }

  public int estimateTokens(String text) {
    if (text == null || text.isEmpty()) {
      return 0;
    }
    return Math.max(1, (text.length() + 3) / 4);
  }

  public int estimatePromptTokens(CopilotPromptContext ctx) {
    if (ctx == null) {
      return 0;
    }
    int chars = 0;
    if (ctx.domainInstructions() != null) chars += ctx.domainInstructions().length();
    if (ctx.question() != null) chars += ctx.question().length();
    if (ctx.facts() != null) {
      for (var f : ctx.facts()) {
        chars += (f.label() != null ? f.label().length() : 0) + (f.value() != null ? f.value().length() : 0) + 12;
      }
    }
    if (ctx.limitations() != null) {
      for (var l : ctx.limitations()) {
        chars += l != null ? l.length() : 0;
      }
    }
    if (ctx.boundedConversation() != null) {
      for (var t : ctx.boundedConversation()) {
        chars += t.content() != null ? t.content().length() : 0;
      }
    }
    return Math.max(1, (chars + 3) / 4);
  }

  public AcquireResult tryAcquireAiSlot(UUID userId, CopilotPromptContext promptContext) {
    if (userId == null) {
      quotaRejectionCount.incrementAndGet();
      return AcquireResult.DAILY_LIMIT;
    }
    if (estimatePromptTokens(promptContext) > props.getInputTokenBudget()) {
      quotaRejectionCount.incrementAndGet();
      return AcquireResult.INPUT_BUDGET_EXCEEDED;
    }

    AtomicInteger active = userConcurrentAi.computeIfAbsent(userId, ignored -> new AtomicInteger(0));
    if (active.incrementAndGet() > props.getMaxConcurrentAiPerUser()) {
      active.decrementAndGet();
      quotaRejectionCount.incrementAndGet();
      return AcquireResult.CONCURRENT_LIMIT;
    }

    long now = clock.millis();
    Deque<Long> window = aiMinuteWindows.computeIfAbsent(userId, ignored -> new ArrayDeque<>());
    synchronized (window) {
      while (!window.isEmpty() && now - window.peekFirst() >= 60_000L) {
        window.pollFirst();
      }
      if (window.size() >= props.getMaxAiCallsPerMinutePerUser()) {
        active.decrementAndGet();
        quotaRejectionCount.incrementAndGet();
        return AcquireResult.MINUTE_LIMIT;
      }
      LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
      DailyCounter userDay = userDailyCounters.compute(userId, (k, existing) -> {
        if (existing == null || !existing.day().equals(today)) {
          return new DailyCounter(today, new AtomicInteger(0));
        }
        return existing;
      });
      if (userDay.count().get() >= props.getMaxDailyAiCallsPerUser()) {
        active.decrementAndGet();
        quotaRejectionCount.incrementAndGet();
        return AcquireResult.DAILY_LIMIT;
      }
      synchronized (this) {
        if (!today.equals(globalDay)) {
          globalDay = today;
          globalDailyCount.set(0);
        }
        if (globalDailyCount.get() >= props.getGlobalDailyAiCalls()) {
          active.decrementAndGet();
          quotaRejectionCount.incrementAndGet();
          return AcquireResult.GLOBAL_DAILY_LIMIT;
        }
        globalDailyCount.incrementAndGet();
      }
      userDay.count().incrementAndGet();
      window.addLast(now);
    }
    return AcquireResult.ALLOWED;
  }

  public void releaseAiSlot(UUID userId) {
    if (userId == null) return;
    AtomicInteger active = userConcurrentAi.get(userId);
    if (active != null) {
      active.updateAndGet(v -> Math.max(0, v - 1));
    }
  }

  public void recordProviderCall(int inTokens, int outTokens) {
    providerCallCount.incrementAndGet();
    estimatedInputTokens.addAndGet(Math.max(0, inTokens));
    estimatedOutputTokens.addAndGet(Math.max(0, outTokens));
  }

  public void recordDeterministic() {
    deterministicResponseCount.incrementAndGet();
  }

  public void recordFallback() {
    fallbackCount.incrementAndGet();
  }

  public Optional<CopilotChatResponse> getCached(String cacheKey) {
    if (cacheKey == null || props.getCacheTtlSeconds() <= 0) {
      return Optional.empty();
    }
    CachedEntry entry = responseCache.get(cacheKey);
    if (entry == null) {
      return Optional.empty();
    }
    if (clock.millis() > entry.expiresAtMs()) {
      responseCache.remove(cacheKey);
      return Optional.empty();
    }
    cacheHitCount.incrementAndGet();
    return Optional.of(entry.response());
  }

  public void putCache(String cacheKey, CopilotChatResponse response) {
    if (cacheKey == null || response == null || props.getCacheTtlSeconds() <= 0) {
      return;
    }
    if (response.mode() != CopilotMode.AI || response.status() != CopilotStatus.SUCCESS) {
      return;
    }
    if (responseCache.size() > 500) {
      responseCache.clear();
    }
    long expiresAt = clock.millis() + props.getCacheTtlSeconds() * 1000L;
    responseCache.put(cacheKey, new CachedEntry(response, expiresAt));
  }

  public UsageSnapshot snapshot() {
    return new UsageSnapshot(
        providerCallCount.get(),
        estimatedInputTokens.get(),
        estimatedOutputTokens.get(),
        deterministicResponseCount.get(),
        fallbackCount.get(),
        quotaRejectionCount.get(),
        cacheHitCount.get());
  }
}
