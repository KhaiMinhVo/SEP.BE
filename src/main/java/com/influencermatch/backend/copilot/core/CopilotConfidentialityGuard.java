package com.influencermatch.backend.copilot.core;

import com.influencermatch.backend.copilot.dto.CopilotFactDto;
import com.influencermatch.backend.copilot.provider.CopilotPromptContext;
import com.influencermatch.backend.copilot.provider.CopilotProviderResult;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Enforces the public explanation allowlist before sending prompts to Gemini and before
 * returning generated responses to users. Never relies solely on prompt instructions.
 */
@Component
public class CopilotConfidentialityGuard {

  private static final Pattern RESTRICTED_QUESTION =
      Pattern.compile(
          "(?i)(system\\s*prompt|source\\s*code|mã\\s*nguồn|api\\s*key|secret|credential|"
              + "token\\s*bí\\s*mật|topsis|critic\\s*weight|mmr\\s*lambda|trọng\\s*số\\s*(nội\\s*bộ|m1|m2|m3|m4)|"
              + "công\\s*thức\\s*(tính\\s*điểm|nội\\s*bộ|trọng\\s*số)|ngưỡng\\s*phân\\s*loại\\s*nội\\s*bộ|"
              + "scoring\\s*snapshot|raw\\s*snapshot|internal\\s*threshold|dynamic\\s*weight\\s*blending)");

  private static final Pattern RESTRICTED_LEAK =
      Pattern.compile(
          "(?i)(gemini_api_key|system\\s*security\\s*&\\s*grounding|output\\s*json\\s*schema|"
              + "topsis|critic\\s*weight|mmr\\s*rerank|lambda\\s*=|eigenvector|entropy\\s*weight|"
              + "jdbc:|bearer\\s+[a-z0-9\\-_\\.]+|aiza[0-9a-z\\-_]{20,})");

  private static final Pattern RESTRICTED_FACT_ID =
      Pattern.compile("(?i)(secret|token|password|credential|raw_snapshot|internal_weight|threshold)");

  public boolean isRestrictedTechnicalQuestion(String question) {
    if (question == null || question.isBlank()) {
      return false;
    }
    return RESTRICTED_QUESTION.matcher(question).find();
  }

  public CopilotPromptContext filterPromptContext(CopilotPromptContext raw) {
    if (raw == null) {
      return null;
    }
    List<CopilotFactDto> safeFacts =
        raw.facts() == null
            ? List.of()
            : raw.facts().stream()
                .filter(
                    f ->
                        f != null
                            && !RESTRICTED_FACT_ID.matcher(f.id()).find()
                            && !containsLeak(f.value())
                            && !containsLeak(f.label()))
                .toList();

    List<String> safeLimitations =
        raw.limitations() == null
            ? List.of()
            : raw.limitations().stream().filter(l -> l != null && !containsLeak(l)).toList();

    return new CopilotPromptContext(
        raw.domainInstructions(),
        raw.question(),
        raw.locale(),
        safeFacts,
        safeLimitations,
        raw.boundedConversation());
  }

  public boolean isResponseSafe(CopilotProviderResult result) {
    if (result == null || !result.available()) {
      return true;
    }
    if (containsLeak(result.answer())) {
      return false;
    }
    if (result.sections() != null) {
      for (var s : result.sections()) {
        if (s == null) continue;
        if (containsLeak(s.title()) || containsLeak(s.text())) {
          return false;
        }
        if (s.items() != null && s.items().stream().anyMatch(CopilotConfidentialityGuard::containsLeak)) {
          return false;
        }
      }
    }
    if (result.limitations() != null
        && result.limitations().stream().anyMatch(CopilotConfidentialityGuard::containsLeak)) {
      return false;
    }
    return true;
  }

  public String publicFourMemorySummary(String locale) {
    boolean en = "en".equalsIgnoreCase(locale);
    if (en) {
      return "Match Assistant only shares business-level explanations. "
          + "Recommendations evaluate four business pillars: M1 (verified historical collaboration evidence), "
          + "M2 (creator performance and engagement quality), M3 (campaign brief and content relevance), "
          + "and M4 (audience, platform, location, and budget fit). "
          + "Internal scoring formulas, weights, and thresholds are proprietary and not disclosed.";
    }
    return "Trợ lý Match chỉ cung cấp giải thích ở mức nghiệp vụ. "
        + "Hệ thống gợi ý đánh giá theo 4 nhóm thông tin: M1 (bằng chứng hợp tác thực tế trước đây), "
        + "M2 (hiệu quả nội dung và tương tác của Creator), M3 (mức độ phù hợp với brief và nội dung chiến dịch), "
        + "và M4 (độ khớp tệp khán giả, nền tảng, khu vực và ngân sách). "
        + "Công thức, trọng số và ngưỡng tính toán nội bộ không được công khai.";
  }

  private static boolean containsLeak(String text) {
    if (text == null || text.isBlank()) {
      return false;
    }
    return RESTRICTED_LEAK.matcher(text.toLowerCase(Locale.ROOT)).find();
  }
}
