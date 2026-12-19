package com.influencermatch.backend.copilot.core;

import java.util.Locale;

public enum CopilotDomain {
  MARKETING_RECOMMENDATION,
  COMMERCIAL,
  COLLABORATION_PERFORMANCE,
  DATA_OPERATIONS,
  ACCOUNT_SUBSCRIPTION,
  UNSUPPORTED;

  public static CopilotDomain fromWire(String raw) {
    if (raw == null || raw.isBlank()) {
      return UNSUPPORTED;
    }
    String normalized = raw.trim().toUpperCase(Locale.ROOT);
    for (CopilotDomain d : values()) {
      if (d.name().equals(normalized)) {
        return d;
      }
    }
    return UNSUPPORTED;
  }
}
