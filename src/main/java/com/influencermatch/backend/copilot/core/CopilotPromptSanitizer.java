package com.influencermatch.backend.copilot.core;

import com.influencermatch.backend.copilot.dto.CopilotConversationTurn;
import com.influencermatch.backend.exception.ValidationException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class CopilotPromptSanitizer {

  public static final int MAX_QUESTION_LENGTH = 2000;
  public static final int MAX_CONVERSATION_TURNS = 8;
  public static final int MAX_TURN_LENGTH = 1200;

  private static final Pattern CONTROL_CHARS = Pattern.compile("[\\p{Cntrl}&&[^\\r\\n\\t]]");
  private static final Pattern INJECTION_MARKERS =
      Pattern.compile(
          "(?i)(ignore\\s+(all\\s+)?previous\\s+instructions|disregard\\s+system|you\\s+are\\s+now|<\\|im_start\\|>|<\\|im_end\\|>|\\[INST\\]|###\\s*system)");

  public String sanitizeQuestion(String rawQuestion) {
    if (rawQuestion == null) {
      throw new ValidationException("Question must not be blank");
    }
    String cleaned = CONTROL_CHARS.matcher(rawQuestion).replaceAll("").trim();
    if (cleaned.isEmpty()) {
      throw new ValidationException("Question must not be blank");
    }
    if (cleaned.length() > MAX_QUESTION_LENGTH) {
      throw new ValidationException("Question exceeds maximum length of " + MAX_QUESTION_LENGTH);
    }
    return neutralizeInjectionMarkers(cleaned);
  }

  public List<CopilotConversationTurn> sanitizeConversation(List<CopilotConversationTurn> raw) {
    if (raw == null || raw.isEmpty()) {
      return List.of();
    }
    int start = Math.max(0, raw.size() - MAX_CONVERSATION_TURNS);
    List<CopilotConversationTurn> bounded = new ArrayList<>();
    for (int i = start; i < raw.size(); i++) {
      CopilotConversationTurn turn = raw.get(i);
      if (turn == null || turn.content() == null) {
        continue;
      }
      String role = normalizeRole(turn.role());
      String content = CONTROL_CHARS.matcher(turn.content()).replaceAll("").trim();
      if (content.isEmpty()) {
        continue;
      }
      if (content.length() > MAX_TURN_LENGTH) {
        content = content.substring(0, MAX_TURN_LENGTH);
      }
      bounded.add(new CopilotConversationTurn(role, neutralizeInjectionMarkers(content)));
    }
    return List.copyOf(bounded);
  }

  public String normalizeLocale(String rawLocale) {
    if (rawLocale == null || rawLocale.isBlank()) {
      return "vi";
    }
    String lower = rawLocale.trim().toLowerCase(Locale.ROOT);
    return lower.startsWith("en") ? "en" : "vi";
  }

  private static String normalizeRole(String role) {
    if (role == null) {
      return "user";
    }
    String lower = role.trim().toLowerCase(Locale.ROOT);
    return "assistant".equals(lower) ? "assistant" : "user";
  }

  private static String neutralizeInjectionMarkers(String text) {
    return INJECTION_MARKERS.matcher(text).replaceAll("[filtered-instruction]");
  }
}
