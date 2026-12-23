package com.influencermatch.backend.copilot.adapters.commercial;

import com.influencermatch.backend.cooperation.KpiMetrics;

import com.fasterxml.jackson.databind.JsonNode;
import com.influencermatch.backend.cooperation.DealService;
import com.influencermatch.backend.copilot.context.*;
import com.influencermatch.backend.copilot.core.CopilotDomain;
import com.influencermatch.backend.copilot.dto.*;
import com.influencermatch.backend.security.permission.Permission;
import java.math.*;
import java.time.*;
import java.util.*;
import static com.influencermatch.backend.copilot.adapters.commercial.CommercialIntentResolver.*;
import static com.influencermatch.backend.copilot.adapters.commercial.CommercialReport.map;
import static com.influencermatch.backend.copilot.adapters.commercial.CommercialPortalReads.denied;

/** Creator responses stay local. No campaign budget, unissued offer or claim evidence enters the provider. */
final class CreatorCommercialReport {
  private final AuthorizedCopilotContext ctx;
  private final CommercialPortalReads reads;
  private final DealService deals;
  private final CommercialReport report;
  private final UUID user;
  private final Instant now;

  CreatorCommercialReport(AuthorizedCopilotContext ctx,DealService deals,CommercialPortalReads reads,Clock clock) {
    this.ctx=ctx;
    this.deals=deals;
    this.reads=reads;
    this.user=ctx.actor().userId();
    this.report=new CommercialReport(ctx,deals,null,clock);
    now=clock.instant();
  }

  static AuthorizedCopilotContext authorize(AuthenticatedActor actor,CopilotContextRequest req,String workflow,String locale) {
    if (!actor.isCreator() || req==null || req.entityType()==null || req.campaignId()!=null ||
        req.recommendationRunId()!=null || req.selectedDealIds()!=null && !req.selectedDealIds().isEmpty()) throw denied();
    String type=req.entityType();
    Permission permission=switch(type) {
      case "CHANNEL_CLAIM" -> Permission.VIEW_OWN_CREATOR_CLAIM;
      case "CHANNEL" -> Permission.CLAIM_CREATOR_PROFILE;
      case "RATE_CARD" -> Permission.MANAGE_OWN_CREATOR_PROFILE;
      case "CREATOR_OFFERS","CREATOR_DEAL","COLLABORATION" -> Permission.RESPOND_OWN_COOPERATION;
      default -> throw denied();
    };
    if(!actor.hasPermission(permission) || !(type.startsWith("CHANNEL")?"WF-04":"WF-02").equals(workflow)) throw denied();
    String id=req.entityId();
    if(id!=null) {
      if(Set.of("CREATOR_OFFERS","RATE_CARD").contains(type)) throw denied();
      try { id=UUID.fromString(id).toString(); } catch(IllegalArgumentException ex) { throw denied(); }
    } else if(!Set.of("CREATOR_OFFERS","RATE_CARD","CHANNEL").contains(type)) throw denied();
    return new AuthorizedCopilotContext("COMMERCIAL:CREATOR:"+actor.userId()+":"+workflow+":"+type+":"+id,
        CopilotDomain.COMMERCIAL,workflow,null,type,id,null,locale,actor);
  }

  private String t(String vi,String en) { return report.t(vi,en); }

  CopilotChatResponse answer(String requestId,String intent,String question) {
    String q=fold(question);
    UUID id=ctx.entityId()==null?null:UUID.fromString(ctx.entityId());
    String result=switch(ctx.entityType()) {
      case "CHANNEL_CLAIM" -> verification(q,reads.claim(user,id));
      case "CHANNEL" -> {
        if(id!=null) {
          var oauth=reads.oauth(user,ctx.actor().authVersion(),id);
          if(oauth.isPresent()) yield oauthStatus(oauth.get(),q);
          if(!reads.channels(user).contains(id)) throw denied();
          if(!has(q,"thu cong","manual","evidence","bang chung"))
            yield reads.verified(id)?t("Kênh đã xác minh. Kiểm tra tài khoản được mời và hạn phản hồi.",
                "Channel verified. Check the invited account and response deadline."):
                t("Chưa ghi nhận xác minh hợp lệ. Kiểm tra lại quyền hoặc gửi bằng chứng thủ công.",
                  "No valid verification recorded. Check permissions or submit evidence.");
        }
        yield verification(q,null);
      }
      case "RATE_CARD" -> cards();
      case "CREATOR_OFFERS" -> commercial(Map.of(),intent,q);
      case "CREATOR_DEAL" -> commercial(map(deals.portalGet(id)),intent,q);
      case "COLLABORATION" -> commercial(reads.collaboration(user,id),intent,q);
      default -> throw denied();
    };
    return report.response(requestId,question,result);
  }

  private String cards() {
    var ids=reads.channels(user);
    if(ids.isEmpty()) return t("Chưa có kênh đã liên kết để tra bảng giá.","No linked channel for a rate lookup.");
    var rates=reads.cards(ids.getFirst());
    if(rates.isEmpty()) return t("Chưa có gói dịch vụ đã lưu.","No saved packages.");
    report.sections().add(CopilotSectionDto.table(t("Bảng giá","Rate card"),List.of(t("Gói","Package"),"VND"),
        rates.stream().map(r->List.of(r.platform()+" · "+r.format()+" · "+r.name(),report.money(BigDecimal.valueOf(r.priceVnd())))).toList()));
    return rates.size()+t(" gói đã lưu. Mở một lời mời để so sánh phí với đúng định dạng.",
        " saved packages. Open an invitation to compare fees for the matching format.");
  }

  private String commercial(Map<String,Object> deal,String intent,String q) {
    if(has(q,"ngan sach","budget","creator khac","other creators"))
      return t("Bạn chỉ có thể xem thù lao và lịch hợp tác của mình.","Only your own fees and schedule are available.");
    var work=new CreatorWorkload(report,now);
    if(has(q,"trung lich","lich ban giao","tuan nay","lich lam viec","schedule","overlap","this week","conflict","72 gio"))
      return work.schedule(reads.schedule(user),deal,has(q,"tuan nay","this week"));
    boolean earnings=has(q,"thu nhap","tong gia tri","da thanh toan","da nhan bao nhieu","earnings","income","total value","paid");
    if(earnings || intent.equals("PRIORITIES") || deal.isEmpty() && has(q,"het han","expir","pending","viec","tasks","cho toi","can ky")) {
      var list=((List<?>)deals.portalList()).stream().map(CommercialReport::map).toList();
      String result=earnings?work.earnings(list):work.priorities(list,reads.deadlines(user),reads.schedule(user),q);
      return result+(list.size()>=100?t(" Chỉ xét 100 hồ sơ gần nhất."," Only the latest 100 records are included."):"");
    }
    if(deal.isEmpty()) return t("Mở lời mời để phân tích hoặc hỏi về lịch bàn giao, thu nhập và việc cần làm.",
        "Open an invitation for analysis, or ask about your schedule, earnings or tasks.");
    if (deal.get("collaborationId") instanceof UUID collaboration && has(q,"kpi")
        && has(q,"thieu","thuc te","dat","tien do","missing","met","progress","remaining")) {
      var stats = reads.progress(user,collaboration);
      if (stats.get("totalKpis").equals(0)) return t("Không áp dụng KPI.","No KPI targets.");
      if (stats.get("evaluatedKpis").equals(0)) return t("Chưa có dữ liệu KPI.","KPI data unavailable.");
      var text = new StringBuilder().append(stats.get("achievedKpis")).append("/")
          .append(stats.get("evaluatedKpis")).append(t(" KPI đã đo đạt mục tiêu."," measured KPIs met."));
      for (Object entry : (List<?>)stats.get("kpiResults")) {
        var item=map(entry);
        if (item.get("actual") == null) text.append(" ").append(item.get("type")).append(t(" chưa có dữ liệu."," unavailable."));
        else if ("NOT_ACHIEVED".equals(item.get("status"))) text.append(" ").append(item.get("type"))
            .append(t(" còn thiếu "," remaining ")).append((Long)item.get("target")-(Long)item.get("actual")).append(".");
      }
      return text.toString();
    }
    var p=map(deal.get("lastSentProposal"));
    if(has(q,"brand da dong y","thuong hieu da dong y","has the brand accepted") && deal.get("collaborationId")==null)
      return t("Chưa có xác nhận hợp tác từ thương hiệu. Không thể suy ra từng điều khoản đã được chấp thuận.","The brand has not confirmed the deal. Individual terms cannot be treated as accepted.");
    if(p.isEmpty() || has(q,"ai can ky","ai chua ky","cho ai","who needs to sign","tai sao chua",
        "chua ban giao","hop dong","ky chua","ai ky","chua the","chua bat dau","dong y chua",
        "da dong y","contract","signature","blocking","accepted","next step","tiep theo","trang thai",
        "ban giao duoc","bi chan")
        || Set.of("READINESS","CONTRACT_STATUS","DEAL_STATUS","NEXT_ACTION").contains(intent))
      return readiness(deal);
    var review=new OfferReview(report,reads);
    if(intent.equals("RATE_CARD")) return review.rate(deal);
    if(has(q,"dieu khoan","terms","tieu chi","criteria") && !intent.equals("PROPOSAL_DIFF")) {
      var rows=new ArrayList<String>();
      if(p.get("terms") instanceof String terms && !terms.isBlank()) rows.add(terms);
      if(p.get("deliverables") instanceof JsonNode units)
        for(var unit:units) for(var rule:unit.path("acceptanceChecklist"))
          rows.add(unit.path("contentType").asText("—")+" · "+rule.asText());
      if(rows.isEmpty()) return t("Chưa có điều khoản cụ thể.","No terms were recorded.");
      report.sections().add(CopilotSectionDto.list(t("Điều khoản và tiêu chí đã gửi","Published terms and criteria"),rows));
      return t("Hãy đối chiếu quyền sử dụng, thời điểm thanh toán và tiêu chí duyệt trong bản đã gửi.",
          "Check usage rights, payment timing and acceptance criteria in the published offer.");
    }
    if(Set.of("BASELINE","PROPOSAL_DIFF","NEGOTIATION_HISTORY").contains(intent) ||
        has(q,"thuong luong","negotiat","them nhung","doi gi","revisions")) {
      var history=map(deals.portalHistory((UUID)deal.get("id")));
      if(intent.equals("BASELINE")) return review.baseline(deal,history);
      var sent=OfferReview.sent(history);
      var comparison=new ProposalComparison(report,deal);
      if(intent.equals("NEGOTIATION_HISTORY") || has(q,"thuong luong","negotiat","revisions")) {
        comparison.timeline(sent,report.sections());
        if(!(deal.get("brandResponseCount") instanceof Number b) || !(deal.get("creatorResponseCount") instanceof Number c))
          return t("Chưa có số lượt thương lượng.","Negotiation counts unavailable.");
        return t("Bạn đã điều chỉnh ","Your revisions: ")+c+t(" lần, thương hiệu ",", brand: ")+b+t(" lần.",".");
      }
      return comparison.diff(sent,report.sections(),focus(q));
    }
    if(intent.equals("PROPOSAL_CURRENT")) return new ProposalComparison(report,deal).current(p,focus(q),report.sections());
    if(!has(q,"loi moi","de xuat","nhan","offer","proposal","consider","attention","risky","luu y","kpi","dieu khoan","terms","phi","fee","rate") && !intent.equals("ANALYSIS"))
      return t("Bạn muốn kiểm tra phí, lịch hay thay đổi đề xuất?","Check fees, your schedule or proposal changes?");
    return evaluate(deal,p,review,work);
  }

  private String evaluate(Map<String,Object> deal,Map<String,Object> p,OfferReview review,CreatorWorkload work) {
    if(!(p.get("fee") instanceof BigDecimal fee) || !"VND".equals(p.get("currency")) || !(p.get("deliverables") instanceof JsonNode items))
      return t("Chưa đủ dữ liệu thù lao và ấn phẩm.","Fee or deliverable details unavailable.");
    int count=0;
    var rows=new ArrayList<List<String>>();
    for(var item:items) {
      int qty=item.path("quantity").asInt();
      count+=qty;
      rows.add(List.of(item.path("contentType").asText("—"),String.valueOf(qty),item.path("maxRevisionRounds").asText("—"),
          String.valueOf(item.path("acceptanceChecklist").size())));
    }
    if(count==0) return t("Thiếu số lượng ấn phẩm.","Item count unavailable.");
    report.sections().add(CopilotSectionDto.table(t("Khối lượng","Scope"),
        List.of(t("Loại","Format"),t("SL","Qty"),t("Vòng sửa","Revisions"),t("Tiêu chí","Criteria")),rows));
    String summary=report.money(fee)+t(" cho "," for ")+count+t(" ấn phẩm, trung bình "," items, averaging ")+
        report.money(fee.divide(BigDecimal.valueOf(count),0,RoundingMode.HALF_UP))+
        (KpiMetrics.targets(p).isEmpty()?t(". Chưa có mục tiêu KPI.",". No KPI target recorded.") : ". KPI "+KpiMetrics.summary(p)+".");
    var notes=new ArrayList<String>();
    var dates=CreatorWorkload.proposed(deal);
    if(!dates.isEmpty()) {
      var first=dates.stream().map(CommercialPortalReads.Due::at).min(Instant::compareTo).orElseThrow();
      long days=java.time.temporal.ChronoUnit.DAYS.between(now.atZone(CreatorWorkload.VN).toLocalDate(),first.atZone(CreatorWorkload.VN).toLocalDate());
      summary+=first.isBefore(now)?t(" Hạn đầu đã qua."," First deadline has passed."):
          t(" Số ngày tới hạn đầu: "," Days to first deadline: ")+days+".";
      notes.add(work.schedule(reads.schedule(user),deal,false));
    }
    notes.add(review.rate(deal));
    if(p.get("terms")!=null) notes.add(t("Kiểm tra điều khoản, quyền sử dụng và tiêu chí nghiệm thu trước khi đồng ý.",
        "Check terms, usage rights and acceptance criteria before agreeing."));
    report.sections().add(CopilotSectionDto.list(t("Cần cân nhắc","Considerations"),notes));
    if(deal.get("previousSentProposal")!=null) summary+=" "+review.analysis(deal);
    return summary;
  }

  private String readiness(Map<String,Object> d) {
    if(CreatorWorkload.closed(d)) return t("Hồ sơ đã kết thúc hoặc hết hạn. Kiểm tra trạng thái lời mời.","This record has ended or expired. Check invitation status.");
    if("COMPLETED".equals(d.get("collaborationStatus"))) return t("Hợp tác đã hoàn thành.","Collaboration completed.");
    if("DECLINED".equals(d.get("contractStatus"))) return t("Hợp đồng đã bị từ chối.","Contract declined.");
    if(d.get("collaborationId") instanceof UUID id) {
      if(Boolean.TRUE.equals(d.get("econtractInvitation")) || d.get("contractStatus")!=null) {
        if(d.get("contractStatus")==null) return t("Chưa ghi nhận trạng thái hợp đồng.","Contract status is unavailable.");
        return reads.signing(id).map(report::signing).orElse(t("Chưa có hợp đồng điện tử.","No electronic contract yet."));
      }
      return Boolean.TRUE.equals(d.get("hasFinalContract"))?t("Đã ghi nhận hợp đồng. Kiểm tra lịch bàn giao.","Contract recorded. Check the delivery schedule."):
          t("Chưa có bản hợp đồng cuối. Kiểm tra tài liệu ký tay.","Final contract unavailable. Check manual signing.");
    }
    if(CreatorWorkload.accepted(d)) return t("Bạn đã đồng ý. Đang chờ thương hiệu xác nhận.","You accepted. Brand confirmation is pending.");
    return switch(Objects.toString(map(d.get("lastSentProposal")).get("kind"),"")) {
      case "COUNTEROFFER" -> t("Bạn đã gửi điều chỉnh. Chờ thương hiệu phản hồi.","Your revision awaits the brand’s response.");
      case "OFFER" -> t("Bạn cần kiểm tra và phản hồi đề xuất trước khi chốt.","Review and respond to the offer before confirmation.");
      default -> "SENT".equals(map(d.get("connectRequest")).get("status"))?
          t("Đây là lời mời kết nối. Phản hồi quan tâm chưa tạo cam kết.","This is a connection request. Interest creates no commitment."):
          t("Đang chờ đề xuất chính thức.","Waiting for a formal proposal.");
    };
  }

  private String oauthStatus(CommercialPortalReads.OAuth session,String q) {
    if(has(q,"thu cong","manual","evidence","bang chung")) return verification("manual",null);
    if("TARGET_MISMATCH".equals(session.match()))
      return t("Tài khoản vừa cấp quyền không khớp kênh được mời. Hãy đăng nhập lại đúng kênh.",
          "The authorized account does not match the invitation. Sign in to the invited channel.");
    if("CHANNEL_PLATFORM_ALREADY_LINKED".equals(session.failure()) || "CREATOR_ALREADY_LINKED".equals(session.failure()))
      return t("Liên kết kênh bị trùng. Kiểm tra Kênh liên kết hoặc gửi bằng chứng thủ công.",
          "Channel link conflict. Check Linked Channels or submit evidence.");
    return switch(session.state()) {
      case "EXPIRED" -> verification("expired",null);
      case "NEW","EXCHANGING" -> t("Đang chờ cấp quyền. Hoàn tất đăng nhập trên nền tảng.","Authorization pending. Complete platform sign-in.");
      case "COMPLETED" -> t("Đã hoàn tất cấp quyền. Kiểm tra đúng kênh và hiệu lực lời mời.","Authorization completed. Check channel and invitation validity.");
      case "READY" -> "TIKTOK".equals(session.platform())?
          t("Chưa tự động ghép được kênh TikTok. Kiểm tra username và xác minh thủ công.",
          "TikTok matching is incomplete. Check the handle and verify manually."):
          t("Chọn đúng Trang Facebook hoặc tài khoản Instagram chuyên nghiệp đã cấp quyền.",
          "Choose the authorized Facebook Page or professional Instagram account.");
      default -> verification(q+" "+fold(session.platform()),null);
    };
  }

  private String verification(String q,CommercialPortalReads.Claim claim) {
    String guide=t("Chọn đúng nền tảng và kênh, nhập ghi chú và gửi 1–5 ảnh hoặc liên kết chứng minh quyền quản lý, có tên kênh khớp. Không gửi mật khẩu, OTP hoặc token.",
        "Select the matching platform and account, add a note and submit 1–5 images or links showing ownership and the handle. Never share passwords, OTPs or tokens.");
    if(claim!=null) {
      String reason=claim.reason()==null || claim.reason().isBlank()?"":" "+claim.reason();
      String state=switch(claim.status()) {
        case "PENDING" -> t("Hồ sơ đang chờ xét duyệt. Chưa có thời điểm hoàn tất.","Review pending. No completion time is available.");
        case "APPROVED" -> t("Hồ sơ đã được duyệt.","Claim approved.");
        case "REVOKED" -> t("Xác minh thủ công đã bị thu hồi.","Manual verification revoked.")+reason;
        case "REJECTED" -> t("Hồ sơ bị từ chối.","Claim rejected.")+reason+" "+guide;
        default -> t("Chưa rõ trạng thái.","Unknown status.");
      };
      if (has(q,"bo sung","evidence","thu cong","manual") && !"REJECTED".equals(claim.status())) state+=" "+guide;
      if (has(q,"sau khi duyet","neu duoc duyet","after approval","if approved"))
        state+=" "+verification("after approval",null);
      return state+(claim.linked()?t(" Kênh hiện vẫn được xác minh. Kiểm tra hiệu lực lời mời."," Channel verified. Check invitation validity."):
          claim.invitation()?t(" Chưa xác minh được kênh cho lời mời này."," Channel verification for this invitation is outstanding."):
          t(" Chưa ghi nhận liên kết hợp lệ."," No verified link recorded."));
    }
    if(has(q,"thu cong","bang chung","manual","evidence","bo sung")) return guide;
    if(has(q,"sau khi duyet","neu duoc duyet","after approval","if approved"))
      return t("Khi kênh được liên kết thành công, bạn có thể mở lại lời mời còn hiệu lực và kiểm tra đề xuất.",
        "Once the channel is linked, reopen the invitation if it is still active and review the offer.");
    if(has(q,"huy","cancel")) return t("Nếu đã hủy cấp quyền, hãy bắt đầu lại và chọn đúng tài khoản được mời.","If authorization was cancelled, restart with the invited account.");
    if(has(q,"het han","expired")) return t("Phiên hết hạn cần được khởi động lại từ Kênh liên kết.","Restart an expired session from Linked Channels.");
    if(has(q,"tranh chap","nguoi khac","conflict","already linked","mismatch","khong khop","sai tai khoan"))
      return t("Kiểm tra username và nền tảng được mời. Nếu không khớp, đăng nhập lại đúng kênh. ","Check the invited handle and platform. If different, sign in with the correct channel. ")+guide;
    String hint=has(q,"instagram")?t("Kiểm tra tài khoản Instagram chuyên nghiệp và quyền đã cấp.","Check your professional Instagram account and granted permissions."):
        has(q,"facebook","page")?t("Kiểm tra quyền quản lý Trang Facebook và cấp lại quyền cần thiết.","Check Facebook Page management access and authorize the required permissions."):
        t("Kiểm tra đúng tài khoản được mời và các quyền đã cấp. Mở hồ sơ xác minh để kiểm tra kết quả.",
          "Check the invited account and granted permissions. Open a claim to check its result.");
    return t("Chưa đủ dữ liệu để xác định lỗi OAuth. ","Cannot establish the OAuth error yet. ")+hint;
  }
}
