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
  private final CommercialPortalReads portal;

  @Override
  public CopilotDomain domain() {
    return CopilotDomain.COMMERCIAL;
  }

  @Override
  public Set<String> supportedIntents() {
    return Set.of("RATE_CARD","READINESS","BASELINE","ANALYSIS","GROUP","PRIORITIES","BUDGET_INQUIRY", "BUDGET_EXPLANATION", "PROPOSAL_CURRENT", "DEAL_STATUS", "GENERAL_INQUIRY", "BUDGET_SIMULATION", "DEAL_AFFORDABILITY",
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
            "Hôm nay tôi cần ưu tiên việc gì?",
            "Chiến dịch đang có rủi ro nào?",
            "Tôi có thể chốt những Creator nào trong ngân sách?"),
        List.of(
            "What should I prioritize today?",
            "What are the campaign risks?",
            "Which creators can I afford?"));
  }

  @Override
  public AuthorizedCopilotContext resolveContext(
      AuthenticatedActor actor,
      CopilotContextRequest request,
      String workflow,
      String locale) {
    if (actor.isCreator()) return CreatorCommercialReport.authorize(actor,request,workflow,locale);
    if (workflow!=null && !workflow.equals("WF-02")) throw CommercialPortalReads.denied();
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
    List<UUID> selected=request.selectedDealIds()==null?List.of():request.selectedDealIds();
    if (selected.size()>100 || selected.stream().anyMatch(java.util.Objects::isNull))
      throw new ValidationException("Invalid deal selection");
    selected=selected.stream().distinct().sorted().toList();
    if (!selected.isEmpty()) {
      var allowed=reads.candidates(campaignId,actor.hasPermission(Permission.MANAGE_OWN_COLLABORATION))
          .stream().map(CommercialReadService.Candidate::id).toList();
      if (!allowed.containsAll(selected)) throw new ForbiddenException("Deal selection unavailable");
      key+=":"+selected;
    }
    return new AuthorizedCopilotContext(key, domain(), "WF-02", campaignId,type,id.toString(),null,locale,actor,selected);
  }

  @Override
  public String contextualize(String question, List<CopilotConversationTurn> history) {
    String q=CommercialIntentResolver.fold(question);
    if (CommercialIntentResolver.has(q,"con bang gia","what about my rates","what about their rates")) return "rate card "+question;
    if (CommercialIntentResolver.has(q,"con lich","what about my schedule")) return "schedule "+question;
    if (CommercialIntentResolver.has(q,"neu ky thi","con neu ky","anh huong den ai","what if we sign","who would be affected",
        "con phuong an nao","other combinations","neu chot ho","if we confirm them") && !CommercialIntentResolver.has(q,"@","ky voi ","ky hop dong voi ","sign with ",","," va "," and ")) {
      for (var turn:history.reversed()) {
        if (!"user".equalsIgnoreCase(turn.role())) continue;
        if ("GROUP".equals(CommercialIntentResolver.resolve(turn.content()))) return turn.content()+" "+question;
        break;
      }
    }
    if (CommercialIntentResolver.has(q,"con tien do","con thoi han","con hieu qua","what about timing","what about efficiency")) {
      for (var turn:history.reversed()) {
        if (!"user".equalsIgnoreCase(turn.role())) continue;
        if ("ANALYSIS".equals(CommercialIntentResolver.resolve(turn.content()))) return "trade-off "+question;
        break;
      }
    }
    if (CommercialIntentResolver.focus(q).isEmpty() &&
        CommercialIntentResolver.has(q,"tang bao nhieu","giam bao nhieu","so voi truoc","how much did it","how much more")) {
      for (var turn:history.reversed()) {
        if (!"user".equalsIgnoreCase(turn.role())) continue;
        String field=CommercialIntentResolver.focus(turn.content());
        if (field.equals("fee") || field.equals("kpi")) return field+" changed "+question;
        break;
      }
    }
    return question;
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
    String q=CommercialIntentResolver.fold(question);
    if (ctx.actor().isCreator())
      return java.util.Optional.of(new CreatorCommercialReport(ctx,dealService,portal,clock)
          .answer(requestId,intent.name(),question));
    if (Set.of("RATE_CARD","BASELINE","READINESS").contains(intent.name()))
      return java.util.Optional.of(new CommercialReport(ctx,dealService,reads,clock)
          .brandReview(requestId,intent.name(),question,portal));
    if ("ANALYSIS".equals(intent.name())) {
      if (!"CAMPAIGN".equals(ctx.entityType())) return java.util.Optional.empty();
      return java.util.Optional.of(new CommercialReport(ctx,dealService,reads,clock).answer(requestId,"PROPOSAL_DIFF",question));
    }
    if (!ctx.selectedDealIds().isEmpty() && !intent.name().startsWith("BUDGET_") && CommercialIntentResolver.has(q,"chot","ky voi","anh huong","het han","nhom","confirm","sign","affect","expire","selected"))
      intent=new CopilotIntent("GROUP");
    if ("CAMPAIGN".equals(ctx.entityType()) && CommercialIntentResolver.has(q,"chot ","ky voi ","ky hop dong voi ","confirm ","sign with ")
        && !CommercialIntentResolver.has(q,"ngan sach de chot","co the chot bao nhieu","con bao nhieu ngan sach","budget to confirm","toi da","ngan sach con","bao nhieu de chot")
        && !"BUDGET_SIMULATION".equals(intent.name()) && !"BUDGET_EXPLANATION".equals(intent.name()))
      intent=new CopilotIntent("GROUP");
    if (intent.name().equals("BUDGET_INQUIRY") || intent.name().equals("BUDGET_EXPLANATION")) {
      if ("DEAL".equals(ctx.entityType())) dealService.get(ctx.campaignId(), UUID.fromString(ctx.entityId()));
      if ("COLLABORATION".equals(ctx.entityType())) reads.dealFor(ctx.campaignId(),UUID.fromString(ctx.entityId()));
      return java.util.Optional.empty();
    }
    return java.util.Optional.of(new CommercialReport(ctx,dealService,reads,clock).answer(requestId,intent.name(),question));
  }

  @Override
  public boolean canAnswerDeterministically(CopilotEvidence evidence, String question) {
    return "BUDGET_INQUIRY".equals(evidence.intent().name()) || evidence.facts().stream().anyMatch(f->f.id().equals("missing"));
  }

  @Override
  public CopilotChatResponse verifyAnswer(CopilotChatResponse response, CopilotEvidence evidence) {
    if ("ANALYSIS".equals(evidence.intent().name())) {
      var ordered=CommercialResponseValidator.ordered(response.answer(),evidence.facts());
      return ordered.isEmpty()?buildFallback(response.requestId(),evidence,""):
          analysisResponse(response.requestId(),evidence,ordered,CopilotMode.AI);
    }
    // Gemini identifies the relevant relationship. Render all claims from authorized amounts only.
    var ids=response.sections().stream().filter(s->"FACTS".equals(s.type()) && s.factIds()!=null)
        .flatMap(s->s.factIds().stream()).toList();
    if (ids.size()!=3 || !ids.containsAll(List.of("available_to_invite","remaining_budget","pending_signature_budget"))
        || !new BudgetAnswer(evidence).verified(response.answer(),ids))
      return buildFallback(response.requestId(), evidence, "");
    return budgetResponse(response.requestId(),evidence,ids.getFirst(),CopilotMode.AI);
  }

  private CopilotChatResponse budgetResponse(String requestId,CopilotEvidence evidence,String question,CopilotMode mode) {
    boolean en="en".equals(evidence.context().locale());
    var notes=new ArrayList<>(evidence.limitations());
    if (mode==CopilotMode.DETERMINISTIC && "BUDGET_EXPLANATION".equals(evidence.intent().name()))
      notes.add(en?"AI unavailable or unverified. Using system data.":"Dùng dữ liệu hệ thống vì AI chưa trả về kết quả xác thực.");
    var section=CopilotSectionDto.facts(en?"Budget":"Ngân sách",
        evidence.facts().stream().map(CopilotFactDto::id).filter(id->!"budget_status".equals(id)).toList());
    var display=CommercialIntentResolver.expanded(question) ? CopilotChatResponse.DetailDisplay.EXPANDED
        : CopilotChatResponse.DetailDisplay.COLLAPSED;
    return new CopilotChatResponse(requestId,evidence.context().contextKey(),domain().name(),mode,
        CopilotStatus.SUCCESS,new BudgetAnswer(evidence).answer(question),List.of(section),evidence.facts(),
        notes,List.of(),evidence.allowedActions(),evidence.asOf(),display);
  }

  @Override
  @org.springframework.transaction.annotation.Transactional(readOnly=true,
      isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
  @SuppressWarnings("unchecked")
  public CopilotEvidence collectEvidence(AuthorizedCopilotContext context, CopilotIntent intent) {
    if ("ANALYSIS".equals(intent.name())) {
      UUID deal="COLLABORATION".equals(context.entityType())?reads.dealFor(context.campaignId(),UUID.fromString(context.entityId()))
          :UUID.fromString(context.entityId());
      var data=CommercialReport.map(dealService.get(context.campaignId(),deal));
      var report=new CommercialReport(context,dealService,reads,clock);
      String now=clock.instant().toString();
      var facts=new NegotiationAnalysisService(report,now).analyze(data,reads.campaignEnd(context.campaignId()));
      return CopilotEvidence.available(context,intent,facts,List.of(),List.of(new CopilotActionDto("history",
          "en".equals(context.locale())?"View history":"Xem lịch sử","/crm?campaignId="+context.campaignId()+"&view=history&dealId="+deal)),now);
    }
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
    if ("ANALYSIS".equals(evidence.intent().name())) {
      String focus=CommercialIntentResolver.focus(sanitizedQuestion);
      return new CopilotPromptContext(
          "Interpret the verified observations. Order them to explain the main trade-off first, then risks. "
          +"Return only a comma-separated permutation of all fact IDs in answer. No prose, amounts or prices.",
          "Prioritize "+(focus.isBlank()?"overall benefits and drawbacks":focus),
          evidence.context().locale(),evidence.facts(),List.of(),List.of());
    }
    return new CopilotPromptContext(
        "Select the three relevant facts in the most useful order. Use one FACTS section with only "
            + "available_to_invite, remaining_budget, pending_signature_budget. In answer return the same ordered "
            + "ID=value pairs separated by | with exact raw values. The client localizes these claims. No extra text.",
        CommercialIntentResolver.inviting(sanitizedQuestion)
            ? "Explain why the invitation limit differs from confirmation capacity."
            : "Explain how pending signatures affect confirmation capacity.",
        evidence.context().locale(),
        evidence.facts(),
        evidence.limitations(),
        List.of());
  }

  private CopilotChatResponse analysisResponse(String requestId,CopilotEvidence evidence,List<CopilotFactDto> ordered,CopilotMode mode) {
    boolean en="en".equals(evidence.context().locale());
    boolean missing=ordered.getFirst().id().equals("missing");
    var highlights=ordered.stream().filter(f->Set.of("tradeoff","fee","efficiency","target","deadline","rounds","terms","no_kpi","missing","volume").contains(f.id())).toList();
    var details=ordered.stream().filter(f->!highlights.contains(f)).map(CopilotFactDto::value).toList();
    String answer=(highlights.isEmpty()?ordered:highlights).stream().map(CopilotFactDto::value).collect(java.util.stream.Collectors.joining("\n"));
    if (!missing) answer+=en?"\nCompare these trade-offs against your priorities. No market benchmark is available.":
        "\nHãy cân nhắc theo mục tiêu chiến dịch. Chưa có dữ liệu giá thị trường để kết luận mức phí hợp lý.";
    var notes=mode==CopilotMode.AI || missing?List.<String>of():List.of(en?"Using verified system analysis.":"Đang dùng phân tích từ số liệu hệ thống.");
    return new CopilotChatResponse(requestId,evidence.context().contextKey(),domain().name(),mode,CopilotStatus.SUCCESS,
        answer,details.isEmpty() || highlights.isEmpty()?List.of():List.of(CopilotSectionDto.list(
            en?"Published proposal comparison":"So sánh hai đề xuất đã gửi",details)),
        List.of(),notes,List.of(),evidence.allowedActions(),evidence.asOf(),
        details.isEmpty() || highlights.isEmpty()?CopilotChatResponse.DetailDisplay.NONE:CopilotChatResponse.DetailDisplay.COLLAPSED);
  }

  @Override
  public CopilotChatResponse buildFallback(
      String requestId,
      CopilotEvidence evidence,
      String sanitizedQuestion) {
    boolean en = "en".equals(evidence.context().locale());
    if ("ANALYSIS".equals(evidence.intent().name()))
      return analysisResponse(requestId,evidence,evidence.facts(),CopilotMode.DETERMINISTIC);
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

    return budgetResponse(requestId,evidence,sanitizedQuestion,CopilotMode.DETERMINISTIC);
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

}
