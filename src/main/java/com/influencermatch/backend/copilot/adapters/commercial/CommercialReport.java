package com.influencermatch.backend.copilot.adapters.commercial;

import com.influencermatch.backend.cooperation.*;
import com.influencermatch.backend.copilot.context.AuthorizedCopilotContext;
import com.influencermatch.backend.copilot.core.*;
import com.influencermatch.backend.copilot.dto.*;
import com.influencermatch.backend.security.permission.Permission;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.*;

/** Per-request report. The provider never receives proposal text, identities or contract fields. */
final class CommercialReport {
  private final AuthorizedCopilotContext ctx;
  private final DealService deals;
  private final CommercialReadService reads;
  private final UUID campaign;
  private final boolean en;
  private final String asOf;
  private final List<CopilotSectionDto> sections = new ArrayList<>();
  private final List<CopilotActionDto> actions = new ArrayList<>();
  private Map<String,Object> deal = Map.of(), offer = Map.of(), budget;
  private UUID id, collaboration;

  CommercialReport(AuthorizedCopilotContext context, DealService deals, CommercialReadService reads, Clock clock) {
    this.ctx=context;
    this.deals=deals;
    this.reads=reads;
    campaign=ctx.campaignId();
    en="en".equals(ctx.locale());
    asOf=clock.instant().toString();
  }

  String t(String vi,String english) { return en ? english : vi; }

  String money(BigDecimal n) {
    if (n==null) return t("Chưa có dữ liệu","Unavailable");
    String s=String.format(Locale.US,"%,.0f",n);
    return en ? "₫"+s : s.replace(',','.')+" ₫";
  }

  @SuppressWarnings("unchecked")
  static Map<String,Object> map(Object value) {
    return value instanceof Map ? (Map<String,Object>)value : Map.of();
  }

  private void action(String target,String label) {
    actions.add(new CopilotActionDto(target,label,"/crm?campaignId="+campaign+"&view="+target+
        (id==null ? "" : "&dealId="+id)));
  }

  private boolean closed() {
    return Set.of("DECLINED","CANCELLED","EXPIRED","REJECTED").contains(deal.get("status"))
        || deal.get("invitationExpirationReason")!=null;
  }

  CopilotChatResponse answer(String requestId,String intent,String question) {
    budget=map(deals.budget(campaign));
    if ("DEAL".equals(ctx.entityType())) id=UUID.fromString(ctx.entityId());
    if ("COLLABORATION".equals(ctx.entityType())) id=reads.dealFor(campaign,UUID.fromString(ctx.entityId()));
    if (id!=null) {
      deal=map(deals.get(campaign,id));
      offer=map(deal.get("lastSentProposal"));
      collaboration=(UUID)deal.get("collaborationId");
    }
    String text=switch(intent) {
      case "DEAL_AFFORDABILITY","BUDGET_SIMULATION" -> affordability(intent,question);
      case "EXPIRY_RISK" -> risk();
      case "CONTRACT_STATUS" -> id==null ? selectDeal() : contract();
      case "PROPOSAL_DIFF","NEGOTIATION_HISTORY" -> id==null ? selectDeal() : history(intent);
      case "NEXT_ACTION" -> next();
      default -> t("Bạn muốn xem ngân sách, thay đổi đề xuất hay bước tiếp theo?",
          "Would you like to check the budget, proposal changes or next steps?");
    };
    return new CopilotChatResponse(requestId,ctx.contextKey(),"COMMERCIAL",CopilotMode.DETERMINISTIC,
        CopilotStatus.SUCCESS,text,List.copyOf(sections),List.of(),List.of(),List.of(),actions,asOf);
  }

  private String selectDeal() {
    action("invitations",t("Xem lời mời","View invitations"));
    return t("Hãy mở một lời mời để kiểm tra đúng hồ sơ.","Open an invitation to select the right deal.");
  }

  private BigDecimal balance(boolean invite) {
    if (!"VND".equals(budget.get("currency")) || !"AVAILABLE".equals(budget.get("status"))) return null;
    return (BigDecimal)budget.get(invite?"availableToInvite":"remainingBudget");
  }

  private String missing() {
    return t("Chưa đủ dữ liệu ngân sách VND để kết luận.","There is insufficient VND budget data to decide.");
  }

  private String affordability(String intent,String question) {
    boolean invite=CommercialIntentResolver.inviting(question);
    boolean simulation=intent.equals("BUDGET_SIMULATION");
    if (id!=null && (closed() || collaboration!=null)) return next();
    if (!simulation && id==null) return selectDeal();
    BigDecimal fee=simulation ? CommercialIntentResolver.amount(question) : (BigDecimal)offer.get("fee");
    if (fee==null) return simulation
        ? t("Hãy nhập một mức phí cụ thể, ví dụ 8 triệu đồng.","Enter one specific fee, for example 8 million VND.")
        : t("Chưa có đề xuất đã gửi. Bạn có thể nhập mức phí giả định.","No published proposal yet. Enter a hypothetical fee.");
    BigDecimal max=balance(invite);
    if (max==null) return missing();
    BigDecimal left=max.subtract(fee);
    boolean ok=left.signum()>=0;
    sections.add(CopilotSectionDto.table(t("Dự toán","Estimate"),List.of(t("Khoản mục","Item"),t("Số tiền","Amount")),
        List.of(List.of(invite?t("Có thể mời","Available to invite"):t("Có thể chốt","Available to confirm"),money(max)),
          List.of(simulation?t("Phí giả định","Hypothetical fee"):t("Phí đề xuất","Proposed fee"),money(fee)),
          List.of(ok?t("Dự kiến còn lại","Projected balance"):t("Vượt ngân sách","Over budget"),money(left.abs())))));
    if (id!=null) action("deal",t("Xem đề xuất","View proposal"));
    return !ok ? t("Không đủ ngân sách. Mức tối đa là ","Insufficient budget. The maximum is ")+money(max.max(BigDecimal.ZERO))
        : invite ? t("Đủ ngân sách để mời. Gửi lời mời chưa giữ phí.","There is room to invite. Sending an invitation does not reserve funds.")
        : t("Đủ ngân sách để chốt. Hãy kiểm tra điều kiện xác nhận trên thỏa thuận.",
            "The fee fits the confirmation budget. Check the agreement for other requirements.");
  }

  private String risk() {
    BigDecimal available=balance(true);
    if (available==null) return missing();
    if (id!=null && closed()) return next();
    if (collaboration!=null) {
      if (reads.pending(campaign,collaboration)) available=available.subtract((BigDecimal)deal.get("agreedFee"));
    } else if (id!=null) {
      if (offer.isEmpty()) return t("Chưa có đề xuất đã gửi để dự tính.","No published offer to simulate.");
      BigDecimal fee=(BigDecimal)offer.get("fee");
      if (balance(false)==null) return missing();
      if (fee.compareTo(balance(false))>0) return affordability("DEAL_AFFORDABILITY","");
      available=available.subtract(fee);
    }
    List<List<String>> rows=new ArrayList<>();
    for (var item:reads.activeOffers(campaign)) {
      if (item.id().equals(id)) continue;
      rows.add(List.of(item.creator(),money(item.fee()),item.fee().compareTo(available)>0
          ? t("Nguy cơ hết hạn","At risk") : t("Trong ngân sách","Within budget")));
    }
    if (!rows.isEmpty()) sections.add(CopilotSectionDto.table(t("Dự kiến","Projection"),
        List.of(t("Nhà sáng tạo","Creator"),t("Phí","Fee"),t("Đánh giá","Assessment")),rows));
    return (id==null?t("Ngân sách để mời hiện tại","Current invitation budget"):
        t("Ngân sách để mời dự kiến sau khi ký","Projected invitation budget after signing"))+" · "+money(available)
        +(rows.isEmpty()?t(". Không còn lời mời khác cần xét.",". No other active invitations."):"");
  }

  private String history(String intent) {
    var data=map(deals.history(campaign,id));
    var sent=((List<?>)data.get("proposals")).stream().map(CommercialReport::map)
        .filter(p->p.get("sentAt")!=null).toList();
    action("deal",t("Xem đề xuất","View proposal"));
    action("history",t("Xem lịch sử","View history"));
    if (sent.isEmpty()) return t("Chưa có đề xuất đã gửi.","No published proposals yet.");
    var comparison=new ProposalComparison(this,deal);
    if (intent.equals("PROPOSAL_DIFF")) return comparison.diff(sent,sections);
    comparison.timeline(sent,sections);
    return t("Lượt thương lượng · Thương hiệu ","Negotiation rounds · Brand ")+deal.get("brandResponseCount")+
        t(" · Nhà sáng tạo "," · Creator ")+deal.get("creatorResponseCount")+". "+guidance();
  }

  private String guidance() {
    if ("BUDGET_EXCEEDED".equals(deal.get("invitationExpirationReason"))) return t("Lời mời hết hạn do thiếu ngân sách.","Invitation expired due to insufficient budget.");
    if ("TIMEOUT".equals(deal.get("invitationExpirationReason")) || "EXPIRED".equals(deal.get("status"))) return t("Đã hết hạn phản hồi.","The response deadline has passed.");
    if ("DECLINED".equals(deal.get("contractStatus"))) return t("Hợp đồng đã bị từ chối.","Contract declined.");
    if (closed()) return "CANCELLED".equals(deal.get("status"))?t("Thỏa thuận đã hủy.","Deal cancelled."):t("Đề xuất đã bị từ chối.","Proposal declined.");
    if (collaboration!=null) return t("Đã xác nhận hợp tác. Phí đã được tính vào cam kết.","Confirmed. This fee is already committed.");
    if (Set.of("ARCHIVED","CLOSED","COMPLETED").contains(Objects.toString(deal.get("campaignStatus"),"")))
      return t("Chiến dịch chỉ còn cho phép xem.","Campaign is read-only.");
    if (offer.isEmpty()) return switch(Objects.toString(map(deal.get("connectRequest")).get("status"),"NONE")) {
      case "SENT" -> t("Chờ nhà sáng tạo phản hồi kết nối.","Waiting for a connection response.");
      case "INTERESTED" -> t("Nhà sáng tạo quan tâm. Hãy chuẩn bị đề xuất.","The creator is interested. Prepare a proposal.");
      case "EXPIRED" -> t("Lời mời kết nối đã hết hạn.","Connection request expired.");
      default -> t("Kiểm tra bản nháp trước khi gửi.","Review the draft before sending.");
    };
    if ("COUNTEROFFER".equals(offer.get("kind")) && Boolean.TRUE.equals(deal.get("proposalDraft")))
      return t("Có bản nháp chưa gửi. Hãy đối chiếu với đề xuất mới nhất từ nhà sáng tạo.","An unsent draft exists. Compare it with the last creator proposal.");
    if (balance(false)!=null && ((BigDecimal)offer.get("fee")).compareTo(balance(false))>0)
      return t("Chưa đủ ngân sách để chốt. Còn ","Insufficient budget to confirm. Available ")+money(balance(false));
    if (Objects.equals(deal.get("acceptedRevision"),offer.get("revision")))
      return t("Nhà sáng tạo đã đồng ý. Kiểm tra điều kiện chốt.","Creator accepted. Check confirmation requirements.");
    return "COUNTEROFFER".equals(offer.get("kind")) ? t("Hãy xem thay đổi từ nhà sáng tạo trước khi quyết định.","Review the creator’s changes before deciding.")
        : t("Chờ nhà sáng tạo phản hồi.","Waiting for the creator.");
  }

  private String next() {
    if (id==null) {
      if (ctx.actor().hasPermission(Permission.MANAGE_OWN_SHORTLIST)) action("channels",t("Chọn kênh","Select channels"));
      action("invitations",t("Xem lời mời","View invitations"));
      return t("Chọn kênh để soạn lời mời hoặc mở một thỏa thuận để xem bước tiếp theo.","Select channels to compose an invitation or open a deal for next steps.");
    }
    if (collaboration!=null && !closed()) return guidance()+" "+contract();
    action(closed()?"history":"deal",closed()?t("Xem lịch sử","View history"):t("Xem chi tiết","View details"));
    return guidance();
  }

  private String contract() {
    if (closed()) return guidance();
    if (collaboration==null) {
      action("deal",t("Xem đề xuất","View proposal"));
      return t("Chưa chốt thỏa thuận. Hãy kiểm tra đề xuất.","Deal not confirmed yet. Review the proposal.");
    }
    if (!ctx.actor().hasPermission(Permission.MANAGE_OWN_COLLABORATION))
      return t("Bạn cần quyền xem hợp tác để kiểm tra hợp đồng.","Collaboration access is required to inspect signing.");
    if (!Boolean.TRUE.equals(deal.get("econtractInvitation"))) return Boolean.TRUE.equals(deal.get("hasFinalContract"))
        ? t("Đã ghi nhận hợp đồng.","Contract recorded.") : t("Kiểm tra tài liệu ký tay trong hồ sơ hợp tác.","Check the manual contract in the collaboration.");
    var status=reads.signing(campaign,collaboration);
    if (status.isEmpty()) return t("Chưa có hợp đồng điện tử.","No electronic contract yet.");
    var s=status.get();
    if ("DECLINED".equals(s.state())) return t("Hợp đồng đã bị từ chối.","Contract declined.");
    action("contract",t("Xem hợp đồng","View contract"));
    String done=t("Hoàn tất","Done"), waiting=t("Chưa hoàn tất","Pending");
    boolean ready=s.brand() && s.creator() && s.ready();
    sections.add(CopilotSectionDto.table(t("Tiến trình ký","Signing progress"),List.of(t("Bước","Step"),t("Trạng thái","Status")),
        List.of(List.of(t("Xác nhận","Confirmation"),done),List.of(t("Thương hiệu ký","Brand signature"),s.brand()?done:waiting),
          List.of(t("Nhà sáng tạo ký","Creator signature"),s.creator()?done:waiting),
          List.of(t("Lưu bản cuối","Final document"),s.ready()?done:waiting),
          List.of(t("Bàn giao","Delivery"),ready?t("Sẵn sàng","Ready"):waiting))));
    if (ready) return t("Đã có bản ký cuối. Kiểm tra bàn giao.","Final document saved. Review delivery.");
    if (s.brand() && s.creator()) return t("Đã ký đủ, đang chờ lưu bản cuối.","Both signed. Waiting for the final file.");
    if ("FAILED".equals(s.state()) || "VOIDED".equals(s.state()))
      return t("Yêu cầu ký đã dừng. Kiểm tra chi tiết hợp đồng.","Signing has stopped. Check the contract details.");
    if (!"SIGNING".equals(s.state())) return t("Kiểm tra trạng thái chuẩn bị hợp đồng.","Check contract preparation.");
    if (!s.brand()) return t("Chờ thương hiệu ký.","Waiting for the brand signature.");
    return s.released()?t("Chờ nhà sáng tạo ký.","Waiting for the creator signature."):t("Chờ chuyển hợp đồng cho nhà sáng tạo.","Waiting for release to the creator.");
  }
}