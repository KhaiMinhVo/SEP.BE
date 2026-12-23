package com.influencermatch.backend.copilot.dto;

import java.util.List;

public record CopilotSectionDto(
    String type,
    String title,
    String text,
    List<String> items,
    List<String> factIds,
    List<String> columns,
    List<List<String>> rows) {

  public static CopilotSectionDto text(String title, String text) {
    return new CopilotSectionDto("TEXT", title, text, null, null, null, null);
  }

  public static CopilotSectionDto facts(String title, List<String> factIds) {
    return new CopilotSectionDto("FACTS", title, null, null, factIds, null, null);
  }

  public static CopilotSectionDto list(String title, List<String> items) {
    return new CopilotSectionDto("LIST", title, null, items, null, null, null);
  }

  public static CopilotSectionDto table(String title, List<String> columns, List<List<String>> rows) {
    return new CopilotSectionDto("TABLE", title, null, null, null, columns, rows);
  }

  public static CopilotSectionDto warning(String title, List<String> items) {
    return new CopilotSectionDto("WARNING", title, null, items, null, null, null);
  }
}
