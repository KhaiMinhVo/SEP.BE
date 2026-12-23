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
  private static final CopilotIntent RECOMMENDATION_RESULTS = new CopilotIntent("RECOMMENDATION_RESULTS");
  private static final CopilotIntent DISCOVERY_INQUIRY = new CopilotIntent("DISCOVERY_INQUIRY");
  private static final CopilotIntent SHORTLIST_READINESS = new CopilotIntent("SHORTLIST_READINESS");
  private static final CopilotIntent BUDGET_CONTACT_READINESS = new CopilotIntent("BUDGET_CONTACT_READINESS");
  private static final CopilotIntent CREATOR_COLLECTION_HELP = new CopilotIntent("CREATOR_COLLECTION_HELP");
  private static final CopilotIntent ADMIN_SUPPORT_HELP = new CopilotIntent("ADMIN_SUPPORT_HELP");

  private final CampaignService campaignService;
  private final AiRecommendationService aiRecommendationService;
  private final Clock clock;

  @Override
  public CopilotDomain domain() {
    return CopilotDomain.MARKETING_RECOMMENDATION;
  }

  @Override
  public Set<String> supportedIntents() {
    return Set.of(
        "CAMPAIGN_READINESS",
        "DISCOVERY_INQUIRY",
        "SHORTLIST_READINESS",
        "RECOMMENDATION_RESULTS",
        "RECOMMENDATION_RUNS",
        "BUDGET_CONTACT_READINESS",
        "CREATOR_COLLECTION_HELP",
        "ADMIN_SUPPORT_HELP",
        "GENERAL_INQUIRY");
  }

  @Override
  public boolean canAnswerDeterministically(CopilotEvidence evidence, String sanitizedQuestion) {
    if (evidence == null || !evidence.available() || evidence.intent() == null) {
      return false;
    }
    return !CopilotIntent.GENERAL_INQUIRY.equals(evidence.intent());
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
        "Hỏi về mức độ sẵn sàng của chiến dịch, dữ liệu phân tích và lịch sử gợi ý AI.",
        "Ask about campaign readiness, embedding status, and AI recommendation run history.",
        List.of(
            "Chiến dịch này đã sẵn sàng chạy Gợi ý AI chưa?",
            "Dữ liệu phân tích chiến dịch đã sẵn sàng chưa?",
            "Chiến dịch đã có bao nhiêu lượt chạy Gợi ý AI?"),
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
    if (lower.contains("admin")
        || lower.contains("quản trị")
        || lower.contains("hỗ trợ")
        || lower.contains("khiếu nại")
        || lower.contains("support")
        || lower.contains("ticket")
        || ((lower.contains("liên hệ") || lower.contains("contact"))
            && (lower.contains("không được")
                || lower.contains("ko được")
                || lower.contains("không liên hệ")
                || lower.contains("ko liên hệ")
                || lower.contains("báo lỗi")
                || lower.contains("đội ngũ")))) {
      return ADMIN_SUPPORT_HELP;
    }
    if (lower.contains("crawl")
        || lower.contains("thu thập")
        || lower.contains("ngoài hệ thống")
        || lower.contains("thêm creator")
        || lower.contains("không lấy được")
        || lower.contains("ko lấy được")
        || lower.contains("không tìm thấy creator")) {
      return CREATOR_COLLECTION_HELP;
    }
    if (lower.contains("budget")
        || lower.contains("ngân sách")
        || lower.contains("fee")
        || lower.contains("chi phí")
        || lower.contains("báo giá")
        || lower.contains("contact")
        || lower.contains("liên hệ")
        || lower.contains("mời hợp tác")) {
      return BUDGET_CONTACT_READINESS;
    }
    if (lower.contains("shortlist")
        || lower.contains("danh sách chọn")
        || lower.contains("preflight")
        || lower.contains("cold-start")
        || lower.contains("cold start")
        || lower.contains("đủ điều kiện")) {
      return SHORTLIST_READINESS;
    }
    if (lower.contains("discovery")
        || lower.contains("tìm kiếm")
        || lower.contains("bộ lọc")
        || lower.contains("filter")
        || lower.contains("ít kết quả")) {
      return DISCOVERY_INQUIRY;
    }
    if (lower.contains("ready")
        || lower.contains("sẵn sàng")
        || lower.contains("chạy gợi ý")
        || lower.contains("embedding")
        || lower.contains("status")
        || lower.contains("mục tiêu")
        || lower.contains("objective")) {
      return CAMPAIGN_READINESS;
    }
    if (lower.contains("run")
        || lower.contains("lượt chạy")
        || lower.contains("lịch sử")
        || lower.contains("history")) {
      return RECOMMENDATION_RUNS;
    }
    if (lower.contains("matchscore")
        || lower.contains("match score")
        || lower.contains("confidence")
        || lower.contains("primary")
        || lower.contains("provisional")
        || lower.contains("excluded")
        || lower.contains("tại sao")
        || lower.contains("why")
        || lower.contains("m1")
        || lower.contains("m2")
        || lower.contains("m3")
        || lower.contains("m4")
        || lower.contains("loại trừ")
        || lower.contains("gợi ý")) {
      return RECOMMENDATION_RESULTS;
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
    String latestRunStatus = findValue(evidence.facts(), "latest_run_status");
    String latestRunCandidates = findValue(evidence.facts(), "latest_run_candidates");
    String platforms = findValue(evidence.facts(), "platforms");
    String niches = findValue(evidence.facts(), "niches");
    String na = en ? "Not available" : "Chưa có dữ liệu";

    CopilotIntent intent = evidence.intent();
    String answer;
    if (DISCOVERY_INQUIRY.equals(intent)) {
      answer =
          en
              ? String.format(
                  "Discovery uses your campaign criteria (Platforms: %s | Niches: %s). If results are limited, relax soft filters such as follower range or location rather than mandatory platform/status eligibility.",
                  platforms != null ? platforms : na,
                  niches != null ? niches : na)
              : String.format(
                  "Tìm kiếm Creator đang lọc theo tiêu chí chiến dịch (Nền tảng: %s | Ngành hàng: %s). Nếu kết quả ít, bạn có thể nới lỏng bộ lọc mềm như khoảng follower hoặc khu vực thay vì bỏ điều kiện nền tảng bắt buộc.",
                  platforms != null ? platforms : na,
                  niches != null ? niches : na);
    } else if (SHORTLIST_READINESS.equals(intent)) {
      answer =
          en
              ? String.format(
                  "Shortlist & Preflight readiness: Campaign status is %s and embedding is %s. Creators without prior collaboration history (cold-start) remain eligible if they have valid public metrics.",
                  status != null ? status : na,
                  embedding != null ? embedding : na)
              : String.format(
                  "Mức độ sẵn sàng Shortlist: Trạng thái chiến dịch là %s và embedding là %s. Creator chưa có lịch sử hợp tác trước đó (cold-start) vẫn hợp lệ nếu có dữ liệu công khai đầy đủ.",
                  status != null ? status : na,
                  embedding != null ? embedding : na);
    } else if (RECOMMENDATION_RESULTS.equals(intent)) {
      answer =
          en
              ? String.format(
                  "Recommendation Results (%s runs, latest: %s, %s candidates): MatchScore reflects overall fit across M1–M4, while Confidence reflects evidence completeness. Primary = strong fit & evidence; Provisional = promising fit with limited evidence; Excluded = failed mandatory policy/eligibility.",
                  runCount != null ? runCount : "0",
                  latestRunStatus != null ? latestRunStatus : na,
                  latestRunCandidates != null ? latestRunCandidates : "0")
              : String.format(
                  "Kết quả gợi ý AI (%s lượt chạy, gần nhất: %s, %s ứng viên): MatchScore thể hiện độ phù hợp tổng thể qua 4 nhóm M1–M4, còn Độ tin cậy (Confidence) phản ánh độ đầy đủ bằng chứng. Primary = phù hợp & đủ dữ liệu; Provisional = tiềm năng nhưng thiếu một phần dữ liệu; Excluded = không đạt điều kiện bắt buộc.",
                  runCount != null ? runCount : "0",
                  latestRunStatus != null ? latestRunStatus : na,
                  latestRunCandidates != null ? latestRunCandidates : "0");
    } else if (ADMIN_SUPPORT_HELP.equals(intent)) {
      answer =
          en
              ? "To contact Admin or report an issue, click the \"Support\" tab (headset icon) at the top of the Match Assistant drawer to submit a request with your campaign context. If you still cannot reach support, email influencermatch.sep491@gmail.com directly."
              : "Để liên hệ Admin hoặc báo lỗi/khiếu nại, bạn hãy bấm vào tab \"Hỗ trợ\" (biểu tượng tai nghe) ở góc trên khung Trợ lý Match để gửi yêu cầu trực tiếp kèm mã chiến dịch. Nếu vẫn không gửi được hoặc cần hỗ trợ gấp, bạn có thể gửi email tới influencermatch.sep491@gmail.com.";
    } else if (RECOMMENDATION_RUNS.equals(intent)) {
      answer =
          en
              ? String.format(
                  "This campaign has %s AI Recommendation run(s) (latest: %s, %s candidates).",
                  runCount != null ? runCount : "0",
                  latestRunStatus != null ? latestRunStatus : na,
                  latestRunCandidates != null ? latestRunCandidates : "0")
              : String.format(
                  "Chiến dịch hiện có %s lượt chạy Gợi ý AI (lượt gần nhất: %s, %s ứng viên).",
                  runCount != null ? runCount : "0",
                  latestRunStatus != null ? latestRunStatus : na,
                  latestRunCandidates != null ? latestRunCandidates : "0");
    } else if (CREATOR_COLLECTION_HELP.equals(intent)) {
      answer =
          en
              ? "If an external channel cannot be crawled, it's usually due to an incorrect @handle/URL, a private account, or temporary platform limits. Failed attempts do not count toward your 5-creator campaign limit — you can retry or click Support above to report to Admin."
              : "Nếu hệ thống chưa thu thập được kênh ngoài, thường do sai @username/link, kênh đang để riêng tư hoặc nền tảng tạm giới hạn. Lượt thu thập lỗi không tính vào giới hạn 5 kênh của chiến dịch — bạn có thể thử lại hoặc bấm Hỗ trợ ở trên để báo Admin kiểm tra.";
    } else if (BUDGET_CONTACT_READINESS.equals(intent)) {
      answer =
          en
              ? "Budget & Contact Readiness: Estimated fees are reference ranges only and differ from confirmed quotations. You can contact Creators evaluated in a valid Recommendation Run or Shortlist subject to Recommendation Contact Policy."
              : "Ngân sách & Sẵn sàng liên hệ: Phí ước tính chỉ mang tính tham khảo, khác với báo giá đã chốt. Bạn có thể gửi lời mời tới Creator đã được đánh giá trong lượt chạy gợi ý hoặc Shortlist theo chính sách liên hệ.";
    } else {
      boolean embedReady = "READY".equalsIgnoreCase(embedding);
      answer =
          en
              ? String.format(
                  "Campaign status: %s | Embedding status: %s | Recommendation runs: %s.",
                  status != null ? status : na,
                  embedding != null ? embedding : na,
                  runCount != null ? runCount : na)
              : embedReady
                  ? String.format(
                      "Chiến dịch đã sẵn sàng chạy Gợi ý AI (dữ liệu phân tích đã hoàn tất, đã có %s lượt chạy gợi ý).",
                      runCount != null ? runCount : "0")
                  : String.format(
                      "Chiến dịch hiện chưa sẵn sàng chạy Gợi ý AI vì dữ liệu phân tích đang ở trạng thái %s (đã có %s lượt chạy).",
                      embedding != null ? embedding : na,
                      runCount != null ? runCount : "0");
    }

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
