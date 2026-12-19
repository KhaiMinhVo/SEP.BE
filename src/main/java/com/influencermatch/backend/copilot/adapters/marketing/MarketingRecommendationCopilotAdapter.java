package com.influencermatch.backend.copilot.adapters.marketing;

import com.influencermatch.backend.campaign.dto.CampaignResponse;
import com.influencermatch.backend.campaign.service.CampaignService;
import com.influencermatch.backend.copilot.context.AuthenticatedActor;
import com.influencermatch.backend.copilot.context.AuthorizedCopilotContext;
import com.influencermatch.backend.copilot.context.CopilotIntent;
import com.influencermatch.backend.copilot.core.CopilotDomain;
import com.influencermatch.backend.copilot.core.CopilotMode;
import com.influencermatch.backend.copilot.core.CopilotStatus;
import com.influencermatch.backend.copilot.dto.CopilotActionDto;
import com.influencermatch.backend.copilot.dto.CopilotChatResponse;
import com.influencermatch.backend.copilot.dto.CopilotContextRequest;
import com.influencermatch.backend.copilot.dto.CopilotConversationTurn;
import com.influencermatch.backend.copilot.dto.CopilotFactDto;
import com.influencermatch.backend.copilot.dto.CopilotSectionDto;
import com.influencermatch.backend.copilot.provider.CopilotPromptContext;
import com.influencermatch.backend.copilot.registry.CopilotDomainAdapter;
import com.influencermatch.backend.copilot.registry.CopilotDomainMetadata;
import com.influencermatch.backend.copilot.registry.CopilotEvidence;
import com.influencermatch.backend.exception.ForbiddenException;
import com.influencermatch.backend.exception.ValidationException;
import com.influencermatch.backend.recommendation.dto.RecommendationRunView;
import com.influencermatch.backend.recommendation.service.AiRecommendationService;
import com.influencermatch.backend.security.permission.Permission;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * Domain Copilot Adapter for MARKETING_RECOMMENDATION (WF-01 & SP-01, Owner: Vy).
 * Provides read-only campaign readiness, embedding status, and AI recommendation run history.
 */
@Component
@RequiredArgsConstructor
public class MarketingRecommendationCopilotAdapter implements CopilotDomainAdapter {

  private static final String CAMPAIGN_SOURCE_REF = "campaign.summary";
  private static final String RUN_SOURCE_REF = "recommendation.run_history";

  private static final CopilotIntent CAMPAIGN_READINESS = new CopilotIntent("CAMPAIGN_READINESS");
  private static final CopilotIntent RECOMMENDATION_RUNS = new CopilotIntent("RECOMMENDATION_RUNS");

  private final CampaignService campaignService;
  private final AiRecommendationService aiRecommendationService;
  private final Clock clock;

  @Override
  public CopilotDomain domain() {
    return CopilotDomain.MARKETING_RECOMMENDATION;
  }

  @Override
  public Set<String> supportedIntents() {
    return Set.of("CAMPAIGN_READINESS", "RECOMMENDATION_RUNS", "GENERAL_INQUIRY");
  }

  @Override
  public CopilotDomainMetadata metadata() {
    return new CopilotDomainMetadata(
        CopilotDomain.MARKETING_RECOMMENDATION,
        "WF-01",
        "Vy",
        true,
        "Chiến dịch & Gợi ý AI (WF-01)",
        "Campaign & AI Discovery (WF-01)",
        "Hỏi về mức độ sẵn sàng của chiến dịch, trạng thái embedding và lịch sử chạy gợi ý AI.",
        "Ask about campaign readiness, embedding status, and AI recommendation run history.",
        List.of(
            "Chiến dịch này đã sẵn sàng chạy AI Recommendation chưa?",
            "Trạng thái embedding hiện tại của chiến dịch là gì?",
            "Chiến dịch đã có bao nhiêu lượt chạy AI Recommendation?"),
        List.of(
            "Is this campaign ready to run AI Recommendation?",
            "What is the current campaign embedding status?",
            "How many AI Recommendation runs have been completed for this campaign?"));
  }

  @Override
  public AuthorizedCopilotContext resolveContext(
      AuthenticatedActor actor,
      CopilotContextRequest request,
      String workflow,
      String locale) {
    if (!actor.isBrand() || !actor.hasPermission(Permission.VIEW_OWN_CAMPAIGN)) {
      throw new ForbiddenException("Marketing recommendation Copilot requires an authorized Brand account");
    }
    if (request == null || request.campaignId() == null) {
      throw new ValidationException("campaignId is required for MARKETING_RECOMMENDATION inquiry");
    }
    UUID campaignId = request.campaignId();
    String resolvedWorkflow = (workflow == null || workflow.isBlank()) ? "WF-01" : workflow.trim();
    String contextKey = "MARKETING_RECOMMENDATION:CAMPAIGN:" + campaignId + ":BRAND:" + actor.userId();
    return new AuthorizedCopilotContext(
        contextKey,
        CopilotDomain.MARKETING_RECOMMENDATION,
        resolvedWorkflow,
        campaignId,
        request.entityType(),
        request.entityId(),
        request.recommendationRunId(),
        locale,
        actor);
  }

  @Override
  public CopilotIntent resolveIntent(String sanitizedQuestion) {
    if (sanitizedQuestion == null) {
      return CopilotIntent.GENERAL_INQUIRY;
    }
    String lower = sanitizedQuestion.toLowerCase(Locale.ROOT);
    if (lower.contains("run") || lower.contains("lượt chạy") || lower.contains("lịch sử") || lower.contains("history")) {
      return RECOMMENDATION_RUNS;
    }
    if (lower.contains("ready") || lower.contains("sẵn sàng") || lower.contains("embedding") || lower.contains("status")) {
      return CAMPAIGN_READINESS;
    }
    return CopilotIntent.GENERAL_INQUIRY;
  }

  @Override
  public CopilotEvidence collectEvidence(AuthorizedCopilotContext context, CopilotIntent intent) {
    var auth = SecurityContextHolder.getContext().getAuthentication();
    CampaignResponse campaign = campaignService.get(context.campaignId(), auth);
    String observedAt = Instant.now(clock).toString();
    boolean en = "en".equals(context.locale());

    List<CopilotFactDto> facts = new ArrayList<>();
    facts.add(fact("campaign_name", en ? "Campaign Name" : "Tên chiến dịch", campaign.name(), null, CAMPAIGN_SOURCE_REF, observedAt));
    facts.add(fact("campaign_status", en ? "Campaign Status" : "Trạng thái chiến dịch", campaign.status() != null ? campaign.status().name() : null, null, CAMPAIGN_SOURCE_REF, observedAt));
    facts.add(fact("embedding_status", en ? "Embedding Status" : "Trạng thái Embedding", campaign.embeddingStatus(), null, CAMPAIGN_SOURCE_REF, observedAt));
    facts.add(fact("embedding_model", en ? "Embedding Model" : "Mô hình Embedding", campaign.embeddingModel(), null, CAMPAIGN_SOURCE_REF, observedAt));
    facts.add(fact(
        "platforms",
        en ? "Target Platforms" : "Nền tảng mục tiêu",
        campaign.platforms() != null && !campaign.platforms().isEmpty()
            ? String.join(", ", campaign.platforms().stream().map(Enum::name).toList())
            : null,
        null,
        CAMPAIGN_SOURCE_REF,
        observedAt));
    facts.add(fact(
        "niches",
        en ? "Target Niches" : "Ngành hàng mục tiêu",
        campaign.niches() != null && !campaign.niches().isEmpty()
            ? String.join(", ", campaign.niches())
            : null,
        null,
        CAMPAIGN_SOURCE_REF,
        observedAt));
    facts.add(fact(
        "target_creator_count",
        en ? "Target Creator Count" : "Số lượng Creator mục tiêu",
        campaign.targetCreatorCount() != null ? Integer.toString(campaign.targetCreatorCount()) : null,
        en ? "creators" : "creator",
        CAMPAIGN_SOURCE_REF,
        observedAt));

    List<String> limitations = new ArrayList<>();
    if (!"READY".equalsIgnoreCase(campaign.embeddingStatus())) {
      limitations.add(
          en
              ? "Campaign embedding is not READY (" + (campaign.embeddingStatus() != null ? campaign.embeddingStatus() : "UNKNOWN") + "); AI Recommendation requires READY embedding."
              : "Embedding của chiến dịch chưa READY (" + (campaign.embeddingStatus() != null ? campaign.embeddingStatus() : "UNKNOWN") + "); AI Recommendation yêu cầu embedding ở trạng thái READY.");
    }

    if (context.actor().hasPermission(Permission.VIEW_OWN_RECOMMENDATION)) {
      List<RecommendationRunView> runs = aiRecommendationService.runs(context.campaignId());
      facts.add(fact(
          "recommendation_run_count",
          en ? "Recommendation Runs" : "Số lượt chạy AI Recommendation",
          Integer.toString(runs.size()),
          en ? "runs" : "lượt",
          RUN_SOURCE_REF,
          observedAt));
      if (!runs.isEmpty()) {
        RecommendationRunView latest = runs.getFirst();
        facts.add(fact("latest_run_status", en ? "Latest Run Status" : "Trạng thái lượt chạy gần nhất", latest.status(), null, RUN_SOURCE_REF, observedAt));
        facts.add(fact("latest_run_candidates", en ? "Latest Run Candidates" : "Số ứng viên lượt chạy gần nhất", Integer.toString(latest.candidatesCount()), en ? "creators" : "creator", RUN_SOURCE_REF, observedAt));
      } else {
        limitations.add(
            en
                ? "No AI Recommendation runs have been executed for this campaign yet."
                : "Chiến dịch này chưa có lượt chạy AI Recommendation nào.");
      }
    } else {
      limitations.add(
          en
              ? "Actor lacks VIEW_OWN_RECOMMENDATION permission; run history is omitted."
              : "Tài khoản không có quyền VIEW_OWN_RECOMMENDATION; lịch sử lượt chạy được ẩn.");
    }

    limitations.add(
        en
            ? "Read-only scope: Copilot cannot trigger AI Recommendation, modify shortlist, or edit campaign fields."
            : "Phạm vi chỉ đọc: Copilot không thể kích hoạt chạy AI Recommendation, sửa shortlist hoặc chỉnh sửa chiến dịch.");

    return CopilotEvidence.available(
        context,
        intent,
        facts,
        limitations,
        defaultActions(context),
        observedAt);
  }

  @Override
  public CopilotPromptContext buildPromptContext(
      CopilotEvidence evidence,
      String sanitizedQuestion,
      List<CopilotConversationTurn> boundedConversation) {
    String instructions =
        """
        Domain: MARKETING_RECOMMENDATION (WF-01 Campaign Readiness, Embedding Status & AI Recommendation Runs).
        Explain whether the campaign is ready for AI Recommendation, its current embeddingStatus, target platforms/niches, and its recommendation run history.
        Only cite facts provided in AUTHORIZED STRUCTURED FACTS. Never invent scores, creator rankings, or forecast outcomes.
        """;
    return new CopilotPromptContext(
        instructions,
        sanitizedQuestion,
        evidence.context().locale(),
        evidence.facts(),
        evidence.limitations(),
        boundedConversation);
  }

  @Override
  public CopilotChatResponse buildFallback(
      String requestId,
      CopilotEvidence evidence,
      String sanitizedQuestion) {
    boolean en = "en".equals(evidence.context().locale());
    if (!evidence.available()) {
      String msg =
          en
              ? "Campaign and recommendation evidence is currently unavailable."
              : "Dữ liệu chiến dịch và gợi ý AI hiện không khả dụng.";
      return new CopilotChatResponse(
          requestId,
          evidence.context().contextKey(),
          domain().name(),
          CopilotMode.UNAVAILABLE,
          CopilotStatus.UNAVAILABLE,
          msg,
          List.of(CopilotSectionDto.warning(en ? "Unavailable" : "Không khả dụng", evidence.limitations())),
          List.of(),
          evidence.limitations(),
          en ? metadata().suggestedQuestionsEn() : metadata().suggestedQuestionsVi(),
          evidence.allowedActions(),
          evidence.asOf());
    }

    String status = findValue(evidence.facts(), "campaign_status");
    String embedding = findValue(evidence.facts(), "embedding_status");
    String runCount = findValue(evidence.facts(), "recommendation_run_count");
    String na = en ? "Not available" : "Chưa có dữ liệu";

    String answer =
        en
            ? String.format(
                "Campaign status: %s | Embedding status: %s | Recommendation runs: %s.",
                status != null ? status : na,
                embedding != null ? embedding : na,
                runCount != null ? runCount : na)
            : String.format(
                "Trạng thái chiến dịch: %s | Trạng thái Embedding: %s | Số lượt chạy AI Recommendation: %s.",
                status != null ? status : na,
                embedding != null ? embedding : na,
                runCount != null ? runCount : na);

    List<CopilotSectionDto> sections = new ArrayList<>();
    sections.add(CopilotSectionDto.text(en ? "Campaign & AI Readiness" : "Mức độ sẵn sàng Chiến dịch & AI", answer));
    sections.add(
        CopilotSectionDto.facts(
            en ? "Verified Campaign & Run Facts" : "Số liệu chiến dịch & lượt chạy xác thực",
            evidence.facts().stream().map(CopilotFactDto::id).toList()));
    if (!evidence.limitations().isEmpty()) {
      sections.add(
          CopilotSectionDto.warning(
              en ? "Data Scope & Limitations" : "Giới hạn & Lưu ý dữ liệu",
              evidence.limitations()));
    }

    List<String> limitations = new ArrayList<>(evidence.limitations());
    limitations.add(
        en
            ? "Deterministic fallback mode was used (AI interpretation unavailable)."
            : "Đang dùng chế độ tổng hợp xác thực (AI diễn giải tạm thời không khả dụng).");

    return new CopilotChatResponse(
        requestId,
        evidence.context().contextKey(),
        domain().name(),
        CopilotMode.DETERMINISTIC,
        CopilotStatus.SUCCESS,
        answer,
        List.copyOf(sections),
        evidence.facts(),
        List.copyOf(limitations),
        en ? metadata().suggestedQuestionsEn() : metadata().suggestedQuestionsVi(),
        evidence.allowedActions(),
        evidence.asOf());
  }

  private List<CopilotActionDto> defaultActions(AuthorizedCopilotContext context) {
    boolean en = "en".equals(context.locale());
    return List.of(
        new CopilotActionDto(
            "OPEN_CAMPAIGN_DETAIL",
            en ? "Open Campaign Detail" : "Xem chi tiết chiến dịch",
            "/campaigns/detail?campaignId=" + context.campaignId()),
        new CopilotActionDto(
            "OPEN_SHORTLIST",
            en ? "Open Shortlist" : "Mở Shortlist",
            "/creators/shortlist?campaignId=" + context.campaignId()),
        new CopilotActionDto(
            "OPEN_RECOMMENDATIONS",
            en ? "Open AI Recommendations" : "Mở AI Recommendations",
            "/recommendations?campaignId=" + context.campaignId()));
  }

  private static CopilotFactDto fact(
      String id, String label, String value, String unit, String sourceRef, String observedAt) {
    return new CopilotFactDto(id, label, value, unit, sourceRef, observedAt);
  }

  private static String findValue(List<CopilotFactDto> facts, String id) {
    return facts.stream()
        .filter(f -> id.equals(f.id()))
        .map(CopilotFactDto::value)
        .filter(java.util.Objects::nonNull)
        .findFirst()
        .orElse(null);
  }
}
