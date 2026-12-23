package com.influencermatch.backend.copilot.core;

import com.influencermatch.backend.copilot.dto.CopilotActionDto;
import com.influencermatch.backend.copilot.dto.CopilotFactDto;
import com.influencermatch.backend.copilot.dto.CopilotSectionDto;
import com.influencermatch.backend.copilot.provider.CopilotProviderResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class CopilotResponseValidator {

  private static final Set<String> ALLOWED_SECTION_TYPES =
      Set.of("TEXT", "FACTS", "LIST", "TABLE", "WARNING");

  private static final Set<String> ALLOWED_ACTION_PREFIXES =
      Set.of(
          "/campaigns",
          "/campaigns/detail",
          "/outreach",
          "/crm",
          "/collaboration",
          "/performance",
          "/creators/shortlist",
          "/recommendations",
          "/campaign-history",
          "/subscription",
          "/brand-profile",
          "/data-manager",
          "/admin",
          "/creator");

  private static final Pattern UNSAFE_CONTENT =
      Pattern.compile(
          "(?i)(<\\s*script|<\\s*iframe|<\\s*object|<\\s*embed|javascript\\s*:|data\\s*:\\s*text/html|on(?:error|load|click|mouseover)\\s*=)");

  public record ValidationResult(
      boolean valid,
      String answer,
      List<CopilotSectionDto> sections,
      List<String> limitations,
      List<String> suggestedQuestions,
      String rejectionReason) {

    public static ValidationResult ok(
        String answer,
        List<CopilotSectionDto> sections,
        List<String> limitations,
        List<String> suggestedQuestions) {
      return new ValidationResult(true, answer, sections, limitations, suggestedQuestions, null);
    }

    public static ValidationResult rejected(String reason) {
      return new ValidationResult(false, null, List.of(), List.of(), List.of(), reason);
    }
  }

  public ValidationResult validate(CopilotProviderResult providerResult, List<CopilotFactDto> authorizedFacts) {
    if (providerResult == null || !providerResult.available()) {
      return ValidationResult.rejected("PROVIDER_UNAVAILABLE");
    }
    String answer = providerResult.answer();
    if (answer == null || answer.isBlank() || containsUnsafeContent(answer)) {
      return ValidationResult.rejected("UNSAFE_OR_EMPTY_ANSWER");
    }

    Set<String> validFactIds =
        authorizedFacts == null
            ? Set.of()
            : authorizedFacts.stream().map(CopilotFactDto::id).collect(Collectors.toSet());

    List<CopilotSectionDto> validatedSections = new ArrayList<>();
    if (providerResult.sections() != null) {
      for (CopilotSectionDto s : providerResult.sections()) {
        if (s == null || s.type() == null || !ALLOWED_SECTION_TYPES.contains(s.type())) {
          return ValidationResult.rejected("UNSUPPORTED_SECTION_TYPE");
        }
        if (containsUnsafeContent(s.title()) || containsUnsafeContent(s.text())) {
          return ValidationResult.rejected("UNSAFE_SECTION_CONTENT");
        }
        if (s.items() != null && s.items().stream().anyMatch(CopilotResponseValidator::containsUnsafeContent)) {
          return ValidationResult.rejected("UNSAFE_SECTION_ITEMS");
        }
        if (s.columns() != null && s.columns().stream().anyMatch(CopilotResponseValidator::containsUnsafeContent)) {
          return ValidationResult.rejected("UNSAFE_TABLE_COLUMNS");
        }
        if (s.rows() != null
            && s.rows().stream().anyMatch(row -> row.stream().anyMatch(CopilotResponseValidator::containsUnsafeContent))) {
          return ValidationResult.rejected("UNSAFE_TABLE_ROWS");
        }
        if (s.factIds() != null && !s.factIds().isEmpty()) {
          boolean allValid = s.factIds().stream().allMatch(validFactIds::contains);
          if (!allValid) {
            return ValidationResult.rejected("UNSUPPORTED_FACT_REFERENCE");
          }
        }
        validatedSections.add(s);
      }
    }

    List<String> validatedLimitations = new ArrayList<>();
    if (providerResult.limitations() != null) {
      for (String lim : providerResult.limitations()) {
        if (lim != null && !lim.isBlank() && !containsUnsafeContent(lim)) {
          validatedLimitations.add(lim.trim());
        }
      }
    }

    List<String> validatedQuestions = new ArrayList<>();
    if (providerResult.suggestedQuestions() != null) {
      for (String q : providerResult.suggestedQuestions()) {
        if (q != null && !q.isBlank() && !containsUnsafeContent(q) && validatedQuestions.size() < 4) {
          validatedQuestions.add(q.trim());
        }
      }
    }

    return ValidationResult.ok(
        answer.trim(),
        List.copyOf(validatedSections),
        List.copyOf(validatedLimitations),
        List.copyOf(validatedQuestions));
  }

  public List<CopilotActionDto> filterSafeActions(List<CopilotActionDto> actions) {
    if (actions == null || actions.isEmpty()) {
      return List.of();
    }
    List<CopilotActionDto> safe = new ArrayList<>();
    for (CopilotActionDto action : actions) {
      if (action != null && isSafeActionPath(action.path())) {
        safe.add(action);
      }
    }
    return List.copyOf(safe);
  }

  public static boolean isSafeActionPath(String path) {
    if (path == null || path.isBlank() || path.startsWith("//") || path.contains("\\") || path.contains("#")) {
      return false;
    }
    for (int i = 0; i < path.length(); i++) {
      if (path.charAt(i) <= 0x20) {
        return false;
      }
    }
    String base = path.split("\\?", 2)[0];
    return ALLOWED_ACTION_PREFIXES.contains(base);
  }

  private static boolean containsUnsafeContent(String value) {
    return value != null && UNSAFE_CONTENT.matcher(value).find();
  }
}
