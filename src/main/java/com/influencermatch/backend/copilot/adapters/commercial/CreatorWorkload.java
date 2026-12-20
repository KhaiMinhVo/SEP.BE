package com.influencermatch.backend.copilot.adapters.commercial;

import com.fasterxml.jackson.databind.JsonNode;
import com.influencermatch.backend.copilot.dto.CopilotSectionDto;
import java.math.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import static com.influencermatch.backend.copilot.adapters.commercial.CommercialReport.map;
import static com.influencermatch.backend.copilot.adapters.commercial.CommercialPortalReads.Due;

record CreatorWorkload(CommercialReport report, Instant now) {
  static final ZoneId VN=ZoneId.of("Asia/Ho_Chi_Minh");
  private String t(String vi,String en) {return report.t(vi,en);}
  private String date(Instant at) {
    return DateTimeFormatter.ofPattern(t("dd/MM/yyyy HH:mm","MMM d, yyyy HH:mm"),Locale.ENGLISH).withZone(VN).format(at);
  }
  static boolean closed(Map<String,Object> d) {
    return d.get("invitationExpirationReason")!=null ||
        Set.of("CANCELLED","DECLINED","EXPIRED","REJECTED").contains(Objects.toString(d.get("status"),"")) ||
        Set.of("CANCELLED","TERMINATED").contains(Objects.toString(d.get("collaborationStatus"),""));
  }

  static boolean accepted(Map<String,Object> d) {
    return d.get("acceptedRevision")!=null && d.get("acceptedRevision").equals(map(d.get("lastSentProposal")).get("revision"));
  }

  static List<Due> proposed(Map<String,Object> deal) {
    var result=new ArrayList<Due>();
    if (closed(deal) || deal.get("collaborationId")!=null ||
        !(map(deal.get("lastSentProposal")).get("deliverables") instanceof JsonNode items)) return result;
    for (var item:items) {
      var due=item.path("dueAt");
      int qty=item.path("quantity").asInt();
      if (qty<=0 || due.isMissingNode() || due.isNull()) continue;
      try {
        Instant at=due.isNumber()?Instant.ofEpochSecond(due.asLong()):Instant.parse(due.asText());
        result.add(new Due(null,Objects.toString(deal.get("campaignName"),"—"),at,qty,true));
      } catch (DateTimeException ignored) { /* Legacy rows without a usable deadline. */ }
    }
    return result;
  }

  String schedule(List<Due> active,Map<String,Object> deal,boolean week) {
    var proposed=proposed(deal);
    if (!deal.isEmpty() && deal.get("collaborationId")==null && proposed.isEmpty())
      return t("Chưa có hạn bàn giao hợp lệ để kiểm tra.","No valid proposal deadline to compare.");
    var all=new ArrayList<>(active);
    all.addAll(proposed);
    if (week) {
      var start=now.atZone(VN).toLocalDate().with(DayOfWeek.MONDAY);
      all.removeIf(d->d.at().atZone(VN).toLocalDate().isBefore(start) ||
          !d.at().atZone(VN).toLocalDate().isBefore(start.plusWeeks(1)));
    }
    all.sort(Comparator.comparing(Due::at));
    var near=new HashSet<Due>();
    boolean sameDay=false;
    for(int i=0;i<all.size();i++) for(int j=i+1;j<all.size();j++) {
      var a=all.get(i);
      var b=all.get(j);
      if(Duration.between(a.at(),b.at()).compareTo(Duration.ofHours(72))>0) break;
      if(!proposed.isEmpty() && a.proposed()==b.proposed()) continue;
      sameDay|=a.at().atZone(VN).toLocalDate().equals(b.at().atZone(VN).toLocalDate());
      near.add(a);
      near.add(b);
    }
    var rows=all.stream().map(d->List.of(date(d.at()),d.campaign(),
        d.proposed()?t("Giả định","Proposed"):t("Đã chốt","Confirmed"),String.valueOf(d.count()))).toList();
    if(!rows.isEmpty()) report.sections().add(CopilotSectionDto.table(t("Lịch theo giờ Việt Nam","Vietnam time"),
        List.of(t("Hạn","Due"),t("Chiến dịch","Campaign"),t("Loại","Type"),t("Số lượng","Qty")),rows));
    int current=all.stream().filter(d->!d.proposed()).mapToInt(Due::count).sum();
    int extra=all.stream().filter(Due::proposed).mapToInt(Due::count).sum();
    return t("Cần bàn giao ","Outstanding items: ")+current+t(" ấn phẩm","")+
      (extra==0?"":t(", nếu nhận thêm sẽ là ",", including this offer: ")+(current+extra))+". "+
      (near.isEmpty()?t("Chưa thấy hạn trùng trong 72 giờ.","No overlapping deadlines within 72 hours found."):
          (sameDay?t("Có hạn cùng ngày. ","Some deadlines fall on the same day. "):"")
          +near.stream().mapToInt(Due::count).sum()+t(" ấn phẩm có hạn cách nhau tối đa 72 giờ. Hãy tính thêm thời gian chỉnh sửa.",
          " items have another deadline within 72 hours. Allow time for revisions."));
  }

  String earnings(List<Map<String,Object>> deals) {
    BigDecimal[] totals={BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO};
    boolean incomplete=false;
    for(var d:deals) {
      if(closed(d)) continue;
      var p=map(d.get("lastSentProposal"));
      boolean confirmed=d.get("collaborationId")!=null;
      if(!confirmed && p.isEmpty()) continue;
      if(!"VND".equals(p.get("currency")) || !((confirmed?d.get("agreedFee"):p.get("fee")) instanceof BigDecimal fee)) {
        incomplete=true;
        continue;
      }
      int bucket=confirmed?0:accepted(d)||"COUNTEROFFER".equals(p.get("kind")) ||
          ((Number)d.getOrDefault("creatorResponseCount",0)).intValue()>0?1:2;
      totals[bucket]=totals[bucket].add(fee);
    }
    var labels=List.of(t("Đã xác nhận","Confirmed"),t("Đang trao đổi","Negotiating"),t("Chưa phản hồi","Unanswered"));
    var rows=new ArrayList<List<String>>();
    for(int i=0;i<3;i++) rows.add(List.of(labels.get(i),report.money(totals[i])));
    rows.add(List.of(t("Đã thanh toán","Paid"),t("Chưa có dữ liệu","Unavailable")));
    report.sections().add(CopilotSectionDto.table(t("Giá trị hợp tác","Deal values"),List.of(t("Nhóm","Group"),"VND"),rows));
    return t("Giá trị đã xác nhận ","Confirmed value ")+report.money(totals[0])+
        t(". Chưa có dữ liệu xác nhận số tiền đã thanh toán.",". Actual payment data is unavailable.")+
        (incomplete?t(" Chỉ tính hồ sơ có đủ dữ liệu VND."," Only complete VND records are counted."):"");
  }

  private record Task(int priority,Instant at,String campaign,String description) {}
  String priorities(List<Map<String,Object>> list,Map<UUID,Instant> deadlines,List<Due> schedule,String q) {
    var tasks=new ArrayList<Task>();
    boolean signing=CommercialIntentResolver.has(q,"hop dong","contract","sign");
    boolean expiry=CommercialIntentResolver.has(q,"het han","expir");
    boolean reply=CommercialIntentResolver.has(q,"phan hoi","respond","reply");
    for(var d:list) {
      if(closed(d) || "COMPLETED".equals(d.get("collaborationStatus"))) continue;
      var p=map(d.get("lastSentProposal"));
      boolean sign="WAITING_CREATOR".equals(d.get("contractStatus"));
      boolean respond=d.get("collaborationId")==null && !accepted(d) &&
          ("OFFER".equals(p.get("kind")) || "SENT".equals(map(d.get("connectRequest")).get("status")));
      Instant at=respond?deadlines.get(d.get("id")):null;
      if(signing&&!sign || reply&&!respond || expiry&&(at==null || at.isAfter(now.plus(Duration.ofHours(72))))) continue;
      if(sign || respond) tasks.add(new Task(at!=null&&!at.isAfter(now.plus(Duration.ofHours(24)))?0:1,
          at,Objects.toString(d.get("campaignName"),"—"),sign?t("Chờ bạn ký","Your signature"):
          at!=null&&!at.isAfter(now)?t("Đã quá hạn","Overdue"):t("Chờ phản hồi","Reply pending")));
    }
    if(!signing&&!expiry&&!reply) for(var d:schedule)
      tasks.add(new Task(!d.at().isAfter(now.plus(Duration.ofHours(24)))?0:2,d.at(),d.campaign(),
          (d.at().isBefore(now)?t("Quá hạn · ","Overdue · "):"")+d.count()+t(" ấn phẩm"," items")));
    tasks.sort(Comparator.comparingInt(Task::priority).thenComparing(Task::at,Comparator.nullsLast(Comparator.naturalOrder())));
    if(tasks.isEmpty()) return t("Chưa có việc phù hợp cần xử lý.","No matching tasks are pending.");
    report.sections().add(CopilotSectionDto.table(t("Việc cần xử lý","Tasks"),
        List.of(t("Chiến dịch","Campaign"),t("Công việc","Task"),t("Hạn","Due")),
        tasks.stream().map(a->List.of(a.campaign(),a.description(),a.at()==null?"—":date(a.at()))).toList()));
    var first=tasks.getFirst();
    return tasks.size()+t(" việc cần chú ý. Ưu tiên "," tasks. First review ")+first.campaign()+" · "+first.description()
        +(first.at()==null?"":" · "+date(first.at()));
  }
}
