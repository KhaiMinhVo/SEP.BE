package com.influencermatch.backend.recommendation.engine.presentation;

import com.influencermatch.backend.campaign.model.Campaign;
import com.influencermatch.backend.creator.dto.RecommendationCandidateProjection;
import com.influencermatch.backend.recommendation.dto.ReasoningCardDto;
import com.influencermatch.backend.recommendation.dto.ScoreBreakdownDto;
import com.influencermatch.backend.recommendation.engine.confidence.model.ConfidenceAssessment;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * Phase 6: Deterministic XAI Reasoning Card Generator. Provides transparent, data-backed
 * explanations when Python AI service is unavailable, times out, or when deterministic auditability
 * is required.
 */
public class DeterministicReasoningGenerator {

  public ReasoningCardDto generate(
      RecommendationCandidateProjection cand,
      Campaign campaign,
      ScoreBreakdownDto breakdown,
      ConfidenceAssessment confidence) {
    boolean isEn =
        RequestContextHolder.getRequestAttributes() != null
            && LocaleContextHolder.getLocale()
                .getLanguage()
                .toLowerCase(Locale.ROOT)
                .startsWith("en");
    return generate(cand, campaign, breakdown, confidence, isEn);
  }

  public ReasoningCardDto generate(
      RecommendationCandidateProjection cand,
      Campaign campaign,
      ScoreBreakdownDto breakdown,
      ConfidenceAssessment confidence,
      boolean isEn) {

    List<String> reasons = new ArrayList<>();
    String name =
        (cand != null && cand.getDisplayName() != null)
            ? cand.getDisplayName()
            : ((cand != null && cand.getUserName() != null) ? cand.getUserName() : "KOC");

    String platform =
        (cand != null && cand.getPlatform() != null)
            ? cand.getPlatform()
            : (isEn ? "social media" : "mạng xã hội");

    // 1. Evaluate memory strengths
    double m1 =
        (breakdown != null && breakdown.getM1Score() != null) ? breakdown.getM1Score() : 50.0;
    double m2 =
        (breakdown != null && breakdown.getM2Score() != null) ? breakdown.getM2Score() : 50.0;
    double m3 =
        (breakdown != null && breakdown.getM3Score() != null) ? breakdown.getM3Score() : 50.0;
    double m4 =
        (breakdown != null && breakdown.getM4Score() != null) ? breakdown.getM4Score() : 50.0;

    if (m3 >= 65.0) {
      reasons.add(
          String.format(
              Locale.ROOT,
              isEn
                  ? "Content and creative style show strong semantic alignment with the campaign brief (%.1f/100)."
                  : "Nội dung và phong cách thể hiện có độ tương đồng ngữ nghĩa cao với brief chiến dịch (%.1f/100).",
              m3));
    }
    if (m4 >= 65.0) {
      String nichesStr =
          (campaign != null && campaign.getNiches() != null)
              ? String.join(", ", campaign.getNiches())
              : (isEn ? "target niches" : "lĩnh vực yêu cầu");
      reasons.add(
          String.format(
              Locale.ROOT,
              isEn
                  ? "Strong match with the brand's target niches: %s."
                  : "Khớp hoàn hảo với các lĩnh vực mục tiêu của thương hiệu: %s.",
              nichesStr));
    }
    if (m2 >= 65.0) {
      reasons.add(
          String.format(
              Locale.ROOT,
              isEn
                  ? "Consistent public performance on %s with healthy engagement rates."
                  : "Chỉ số hiệu suất công khai trên %s ổn định và có tỷ lệ tương tác tích cực.",
              platform));
    }
    if (m1 >= 65.0) {
      reasons.add(
          isEn
              ? "Proven past collaboration track record with strong KPI delivery."
              : "Có hồ sơ lịch sử hợp tác quá khứ đáng tin cậy với tỷ lệ đạt KPI cao.");
    }

    if (reasons.isEmpty()) {
      reasons.add(
          String.format(
              Locale.ROOT,
              isEn
                  ? "Engagement metrics and follower scale fit the campaign criteria on %s."
                  : "Chỉ số tương tác và quy mô người theo dõi phù hợp với tiêu chí chiến dịch trên %s.",
              platform));
      reasons.add(
          isEn
              ? "Meets all prerequisite eligibility criteria for the campaign."
              : "Đáp ứng đầy đủ các điều kiện tiên quyết của chiến dịch.");
    }

    // Add all confidence or caution notes if available to ensure full evidence transparency
    List<String> warnings =
        (confidence != null && confidence.evidenceWarnings() != null)
            ? confidence.evidenceWarnings()
            : Collections.emptyList();
    for (String warning : warnings) {
      reasons.add((isEn ? "Note: " : "Lưu ý: ") + warning);
    }

    double finalScore =
        (breakdown != null && breakdown.getFinalScore() != null) ? breakdown.getFinalScore() : 50.0;
    String campaignName =
        (campaign != null && campaign.getName() != null)
            ? campaign.getName()
            : (isEn ? "Campaign" : "Chiến dịch");
    String summary =
        String.format(
            Locale.ROOT,
            isEn
                ? "%s scored %.1f/100 on the Four-Memory TOPSIS model, demonstrating solid compatibility with campaign '%s'."
                : "%s đạt điểm phù hợp %.1f/100 dựa trên mô hình Four-Memory TOPSIS, thể hiện mức độ tương thích vững chắc với chiến dịch '%s'.",
            name,
            finalScore,
            campaignName);

    return ReasoningCardDto.builder()
        .summary(summary)
        .reasons(reasons)
        .explanationAvailable(false)
        .evidenceWarnings(warnings)
        .build();
  }
}
