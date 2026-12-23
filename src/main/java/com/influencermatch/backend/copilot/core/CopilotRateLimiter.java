package com.influencermatch.backend.copilot.core;

import com.influencermatch.backend.exception.BusinessException;
import com.influencermatch.backend.exception.ErrorCode;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class CopilotRateLimiter {

  private static final int DEFAULT_MAX_REQUESTS = 20;
  private static final long DEFAULT_WINDOW_MS = 60_000L;

  private final Clock clock;
  private final int maxRequests;
  private final long windowMs;
  private final Map<UUID, Deque<Long>> windows = new ConcurrentHashMap<>();

  @Autowired
  public CopilotRateLimiter(Clock clock) {
    this(clock, DEFAULT_MAX_REQUESTS, DEFAULT_WINDOW_MS);
  }

  public CopilotRateLimiter(Clock clock, int maxRequests, long windowMs) {
    this.clock = clock;
    this.maxRequests = maxRequests;
    this.windowMs = windowMs;
  }

  public void check(UUID userId) {
    if (userId == null) {
      throw new BusinessException(ErrorCode.UNAUTHENTICATED, "Authentication required");
    }
    long now = clock.millis();
    Deque<Long> deque = windows.computeIfAbsent(userId, ignored -> new ArrayDeque<>());
    synchronized (deque) {
      while (!deque.isEmpty() && now - deque.peekFirst() >= windowMs) {
        deque.pollFirst();
      }
      if (deque.size() >= maxRequests) {
        throw new BusinessException(
            ErrorCode.COPILOT_RATE_LIMITED,
            "Too many Copilot requests. Please wait before trying again.");
      }
      deque.addLast(now);
    }
  }
}
