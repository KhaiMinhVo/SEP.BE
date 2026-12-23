package com.influencermatch.backend.copilot.context;

public record CopilotIntent(String name) {
  public static final CopilotIntent GENERAL_INQUIRY = new CopilotIntent("GENERAL_INQUIRY");
}
