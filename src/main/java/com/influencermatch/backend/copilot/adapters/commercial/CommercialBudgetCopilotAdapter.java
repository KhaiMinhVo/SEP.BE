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
import com.influencermatch.backend.cooperation.CommercialReadService;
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

@Component
@RequiredArgsConstructor
public class CommercialBudgetCopilotAdapter implements CopilotDomainAdapter {

  private static final String BUDGET_SOURCE_REF = "cooperation.budget_summary";
  private final CommercialReadService reads;

  private final DealService dealService;
  private final Clock clock;

  @Override
  public CopilotDomain domain() {
    return CopilotDomain.COMMERCIAL;
  }

  @Override
  public Set<String> supportedIntents() {
    return Set.of("BUDGET_INQUIRY", "GENERAL_INQUIRY", "BUDGET_SIMULATION", "DEAL_AFFORDABILITY",
        "EXPIRY_RISK", "PROPOSAL_DIFF", "NEGOTIATION_HISTORY", "NEXT_ACTION", "CONTRACT_STATUS");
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
    String type = request.entityType() == null ? "CAMPAIGN" : request.entityType();
    if (!Set.of("CAMPAIGN","DEAL","COLLABORATION").contains(type))
      throw new ValidationException("Unsupported CRM context");
    UUID id = campaignId;
    if (!type.equals("CAMPAIGN") || request.entityId()!=null) {
      try { id = UUID.fromString(request.entityId()); }
      catch (IllegalArgumentException | NullPointerException e) { throw new ValidationException("Invalid CRM entity"); }
      if (type.equals("CAMPAIGN") && !campaignId.equals(id)) throw new ValidationException("Campaign mismatch");
    }
    String key = "COMMERCIAL:CAMPAIGN:" + campaignId + ":" + type + ":" + id + ":BRAND:" + actor.userId();
    return new AuthorizedCopilotContext(key, domain(), "WF-02", campaignId,type,id.toString(),null,locale,actor);
  }

  @Override
  public CopilotIntent resolveIntent(String question) {
    return new CopilotIntent(CommercialIntentResolver.resolve(question));
  }

  @Override
  @org.springframework.transaction.annotation.Transactional(readOnly = true,
      isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
  public java.util.Optional<CopilotChatResponse> localAnswer(
      String requestId, AuthorizedCopilotContext ctx, CopilotIntent intent, String question) {
    if (intent.name().equals("BUDGET_INQUIRY")) {
      if ("DEAL".equals(ctx.entityType())) dealService.get(ctx.campaignId(), UUID.fromString(ctx.entityId()));
      if ("COLLABORATION".equals(ctx.entityType())) reads.dealFor(ctx.campaignId(),UUID.fromString(ctx.entityId()));
      return java.util.Optional.empty();
    }
    return java.util.Optional.of(new CommercialReport(ctx,dealService,reads,clock).answer(requestId,intent.name(),question));
  }

  // Only accept a bounded, verifiable interpretation. Model-provided tables and numbers
  // must never override the full set of campaign facts or navigation.
  private String summary(CopilotEvidence evidence) {
    String value = findValue(evidence.facts(),"remaining_budget");
    boolean en = "en".equals(evidence.context().locale());
    if (value == null) return en ? "Remaining budget is unavailable." : "Chưa có dữ liệu ngân sách còn lại.";
    String money = String.format(java.util.Locale.US,"%,.0f",new BigDecimal(value));
    return en ? "Remaining campaign budget is " + money + " VND."
        : "Ngân sách còn lại của chiến dịch là " + money + " VND.";
  }

  private List<String> headlines(CopilotEvidence evidence) {
    boolean en = "en".equals(evidence.context().locale());
    String base = summary(evidence);
    return List.of(base,
        base + (en ? " Pending signatures already count as commitments."
                   : " Phí đang chờ ký đã được tính vào ngân sách cam kết."),
        base + (en ? " Sending an invitation does not reserve funds."
                   : " Gửi lời mời chưa làm phát sinh cam kết ngân sách."));
  }

  @Override
  public CopilotChatResponse verifyAnswer(CopilotChatResponse response, CopilotEvidence evidence) {
    if (!headlines(evidence).contains(response.answer().trim()))
      return buildFallback(response.requestId(), evidence, "");
    boolean en = "en".equals(evidence.context().locale());
    return new CopilotChatResponse(response.requestId(),response.contextKey(),response.domain(),
        CopilotMode.AI,CopilotStatus.SUCCESS,localized(response.answer(),en),budgetSections(evidence,en),
        evidence.facts(),evidence.limitations(),List.of(),response.actions(),evidence.asOf());
  }

  private String localized(String text, boolean en) {
    return en ? text : text.replace(',','.');
  }

  private List<CopilotSectionDto> budgetSections(CopilotEvidence evidence, boolean en) {
    return List.of(CopilotSectionDto.facts(en ? "Budget" : "Ngân sách",
        evidence.facts().stream().map(CopilotFactDto::id).toList()),
        CopilotSectionDto.text(en ? "Commitments" : "Khoản cam kết",
            en ? "Confirmation reserves fees even while signatures are pending. Invitation capacity deducts only signed or recorded commitments. Neither amount proves payment."
               : "Ngân sách để chốt đã trừ cả phí chờ ký. Ngân sách để mời chỉ trừ khoản đã ký hoặc ghi nhận. Các khoản này chưa chứng minh đã thanh toán."));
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
              : "Chưa đủ thông tin ngân sách. Các khoản chưa xác định được hiển thị riêng.");
    }
    if (budget.get("totalBudget") == null) {
      limitations.add(
          en
              ? "The campaign budget has not been set."
              : "Chiến dịch chưa thiết lập tổng ngân sách.");
    }
    limitations.add(
        en
            ? "Read-only scope: Copilot cannot modify budgets, send invitations, or confirm deals."
            : "Trợ lý chỉ đọc dữ liệu. Bạn quyết định khi nào gửi lời mời hoặc chốt hợp tác.");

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
    String topic = CommercialIntentResolver.fold(sanitizedQuestion);
    String focus = CommercialIntentResolver.inviting(sanitizedQuestion) ? "invitations"
        : topic.contains("ky") || topic.contains("commit") || topic.contains("sign") ? "commitments" : "balance";
    return new CopilotPromptContext(
        instructions,
        "Explain " + focus + ". Select the most relevant verified explanation verbatim for the answer field: " + headlines(evidence),
        evidence.context().locale(),
        evidence.facts(),
        evidence.limitations(),
        List.of());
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
          List.of(),
          evidence.allowedActions(),
          evidence.asOf());
    }

    String answer = localized(summary(evidence),en);
    var sections = budgetSections(evidence,en);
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
        List.of(),
        evidence.allowedActions(),
        evidence.asOf());
  }

  private List<CopilotActionDto> defaultActions(AuthorizedCopilotContext context) {
    boolean en = "en".equals(context.locale());
    if (!"CAMPAIGN".equals(context.entityType())) return List.of();
    return List.of(
        new CopilotActionDto(
            "OPEN_CRM",
            en ? "View budget" : "Xem ngân sách",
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
