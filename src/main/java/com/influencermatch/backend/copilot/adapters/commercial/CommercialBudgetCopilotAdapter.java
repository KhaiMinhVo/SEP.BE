package com.influencermatch.backend.copilot.adapters.commercial;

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
import com.influencermatch.backend.cooperation.DealService;
import com.influencermatch.backend.exception.ForbiddenException;
import com.influencermatch.backend.exception.ValidationException;
import com.influencermatch.backend.security.permission.Permission;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Minimal reference adapter for COMMERCIAL (WF-02, Owner: Khải).
 * Provides read-only campaign budget inquiry grounded in {@link DealService#budget(UUID)}.
 */
@Component
@RequiredArgsConstructor
public class CommercialBudgetCopilotAdapter implements CopilotDomainAdapter {

  private static final String BUDGET_SOURCE_REF = "cooperation.budget_summary";
  private static final CopilotIntent BUDGET_INQUIRY = new CopilotIntent("BUDGET_INQUIRY");

  private final DealService dealService;
  private final Clock clock;

  @Override
  public CopilotDomain domain() {
    return CopilotDomain.COMMERCIAL;
  }

  @Override
  public Set<String> supportedIntents() {
    return Set.of("BUDGET_INQUIRY", "GENERAL_INQUIRY");
  }

  @Override
  public CopilotDomainMetadata metadata() {
    return new CopilotDomainMetadata(
        CopilotDomain.COMMERCIAL,
        "WF-02",
        "Khải",
        true,
        "Thương mại & Ngân sách (WF-02)",
        "Commercial & Budget (WF-02)",
        "Hỏi về ngân sách chiến dịch, phần đã cam kết, đang chờ ký và số dư khả dụng để mời Creator.",
        "Ask about campaign budget, committed fees, pending signatures, and available invite balance.",
        List.of(
            "Ngân sách còn lại của chiến dịch là bao nhiêu?",
            "Có bao nhiêu ngân sách đang chờ ký hợp đồng?",
            "Số dư khả dụng để gửi lời mời mới là bao nhiêu?"),
        List.of(
            "What is the remaining campaign budget?",
            "How much budget is pending contract signature?",
            "How much balance is available to send new invitations?"));
  }

  @Override
  public AuthorizedCopilotContext resolveContext(
      AuthenticatedActor actor,
      CopilotContextRequest request,
      String workflow,
      String locale) {
    if (!actor.isBrand() || !actor.hasPermission(Permission.MANAGE_OWN_RELATIONSHIP)) {
      throw new ForbiddenException("Commercial budget inquiry requires an authorized Brand account");
    }
    if (request == null || request.campaignId() == null) {
      throw new ValidationException("campaignId is required for COMMERCIAL budget inquiry");
    }
    UUID campaignId = request.campaignId();
    String resolvedWorkflow = (workflow == null || workflow.isBlank()) ? "WF-02" : workflow.trim();
    String contextKey = "COMMERCIAL:CAMPAIGN:" + campaignId + ":BRAND:" + actor.userId();
    return new AuthorizedCopilotContext(
        contextKey,
        CopilotDomain.COMMERCIAL,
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
    return BUDGET_INQUIRY;
  }

  @Override
  @SuppressWarnings("unchecked")
  public CopilotEvidence collectEvidence(AuthorizedCopilotContext context, CopilotIntent intent) {
    Object raw = dealService.budget(context.campaignId());
    if (!(raw instanceof Map<?, ?> rawMap)) {
      String now = Instant.now(clock).toString();
      return CopilotEvidence.unavailable(
          context,
          intent,
          "BUDGET_SERVICE_UNAVAILABLE",
          List.of(
              "en".equals(context.locale())
                  ? "Budget summary data is currently unavailable."
                  : "Dữ liệu tổng hợp ngân sách hiện không khả dụng."),
          defaultActions(context),
          now);
    }

    Map<String, Object> budget = (Map<String, Object>) rawMap;
    String observedAt = Instant.now(clock).toString();
    boolean en = "en".equals(context.locale());
    String currency = asString(budget.get("currency"));
    String unit = currency == null || currency.isBlank() ? "VND" : currency;

    List<CopilotFactDto> facts = new ArrayList<>();
    facts.add(fact("budget_status", en ? "Budget Assessment Status" : "Trạng thái đánh giá ngân sách", asString(budget.get("status")), null, observedAt));
    facts.add(fact("total_budget", en ? "Total Campaign Budget" : "Tổng ngân sách chiến dịch", formatDecimal(budget.get("totalBudget")), unit, observedAt));
    facts.add(fact("committed_budget", en ? "Committed Budget" : "Ngân sách đã cam kết", formatDecimal(budget.get("committedBudget")), unit, observedAt));
    facts.add(fact("remaining_budget", en ? "Remaining Budget" : "Ngân sách còn lại", formatDecimal(budget.get("remainingBudget")), unit, observedAt));
    facts.add(fact("signed_or_recorded_budget", en ? "Signed / Recorded Budget" : "Ngân sách đã ký / ghi nhận", formatDecimal(budget.get("signedOrRecordedBudget")), unit, observedAt));
    facts.add(fact("pending_signature_budget", en ? "Pending Signature Budget" : "Ngân sách chờ ký", formatDecimal(budget.get("pendingSignatureBudget")), unit, observedAt));
    facts.add(fact("available_to_invite", en ? "Available to Invite" : "Khả dụng để mời mới", formatDecimal(budget.get("availableToInvite")), unit, observedAt));
    facts.add(fact("negotiating_budget", en ? "Negotiating Proposals Total" : "Tổng đề xuất đang thương lượng", formatDecimal(budget.get("negotiatingBudget")), unit, observedAt));
    facts.add(fact("confirmed_creator_count", en ? "Confirmed Creators" : "Số Creator đã xác nhận", formatLong(budget.get("confirmedCreatorCount")), en ? "creators" : "creator", observedAt));

    List<String> limitations = new ArrayList<>();
    String status = asString(budget.get("status"));
    if (!"AVAILABLE".equals(status)) {
      limitations.add(
          en
              ? "Budget assessment status is UNAVAILABLE; committed or remaining VND totals are missing and not assumed to be zero."
              : "Trạng thái đánh giá ngân sách là UNAVAILABLE; các giá trị thiếu được giữ nguyên là chưa có dữ liệu (không quy về 0).");
    }
    if (budget.get("totalBudget") == null) {
      limitations.add(
          en
              ? "Campaign totalBudget is not set."
              : "Chiến dịch chưa thiết lập tổng ngân sách (totalBudget).");
    }
    limitations.add(
        en
            ? "Read-only scope: Copilot cannot modify budgets, send invitations, or confirm deals."
            : "Phạm vi chỉ đọc: Copilot không thể chỉnh sửa ngân sách, gửi lời mời hoặc chốt hợp tác.");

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
        Domain: COMMERCIAL (WF-02 Campaign Budget & Commitments).
        Explain the campaign's budget status, total budget, committed budget, pending signature budget, remaining budget, and available-to-invite balance.
        Only cite facts provided in AUTHORIZED STRUCTURED FACTS. If a fact value is NULL_UNAVAILABLE, explicitly state it is not available.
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
              ? "Commercial budget evidence is currently unavailable."
              : "Dữ liệu ngân sách thương mại hiện không khả dụng.";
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

    String total = findValue(evidence.facts(), "total_budget");
    String committed = findValue(evidence.facts(), "committed_budget");
    String remaining = findValue(evidence.facts(), "remaining_budget");
    String availableToInvite = findValue(evidence.facts(), "available_to_invite");
    String na = en ? "Not available" : "Chưa có dữ liệu";

    String answer =
        en
            ? String.format(
                "Deterministic budget summary: Total = %s VND, Committed = %s VND, Remaining = %s VND, Available to invite = %s VND.",
                total != null ? total : na,
                committed != null ? committed : na,
                remaining != null ? remaining : na,
                availableToInvite != null ? availableToInvite : na)
            : String.format(
                "Tổng hợp ngân sách xác thực: Tổng ngân sách = %s VND, Đã cam kết = %s VND, Còn lại = %s VND, Khả dụng để mời mới = %s VND.",
                total != null ? total : na,
                committed != null ? committed : na,
                remaining != null ? remaining : na,
                availableToInvite != null ? availableToInvite : na);

    List<CopilotSectionDto> sections = new ArrayList<>();
    sections.add(CopilotSectionDto.text(en ? "Budget Summary" : "Tổng quan ngân sách", answer));
    sections.add(
        CopilotSectionDto.facts(
            en ? "Verified Budget Facts" : "Số liệu ngân sách xác thực",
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
            "OPEN_CRM",
            en ? "Open Outreach & CRM" : "Mở Outreach & CRM",
            "/crm?campaignId=" + context.campaignId()),
        new CopilotActionDto(
            "OPEN_CAMPAIGN",
            en ? "Open Campaign Detail" : "Xem chi tiết chiến dịch",
            "/campaigns/detail?campaignId=" + context.campaignId()));
  }

  private static CopilotFactDto fact(
      String id, String label, String value, String unit, String observedAt) {
    return new CopilotFactDto(id, label, value, unit, BUDGET_SOURCE_REF, observedAt);
  }

  private static String formatDecimal(Object raw) {
    if (raw == null) return null;
    if (raw instanceof BigDecimal bd) return bd.stripTrailingZeros().toPlainString();
    return raw.toString();
  }

  private static String formatLong(Object raw) {
    if (raw == null) return null;
    if (raw instanceof Number n) return Long.toString(n.longValue());
    return raw.toString();
  }

  private static String asString(Object raw) {
    return raw == null ? null : raw.toString();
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
