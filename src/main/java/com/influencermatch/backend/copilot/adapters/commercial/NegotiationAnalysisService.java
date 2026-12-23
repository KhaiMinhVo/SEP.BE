package com.influencermatch.backend.copilot.adapters.commercial;

import com.influencermatch.backend.cooperation.KpiMetrics;

import com.fasterxml.jackson.databind.JsonNode;
import com.influencermatch.backend.copilot.dto.CopilotFactDto;
import java.math.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** Only localized, computed observations leave this service. Never forward free-text terms. */
final class NegotiationAnalysisService {
  private final CommercialReport report;
  private final String asOf;
  private final List<CopilotFactDto> facts=new ArrayList<>();
  NegotiationAnalysisService(CommercialReport report,String asOf) { this.report=report; this.asOf=asOf; }
  private String t(String vi,String en) { return report.t(vi,en); }
  private void add(String code,String text) {
    facts.add(new CopilotFactDto(code,code,text,null,"published_proposals",asOf));
  }
  private static BigDecimal number(Object raw) { return raw==null?null:new BigDecimal(raw.toString()); }
  private String percent(BigDecimal before,BigDecimal after) {
    if (before.signum()==0) return "";
    var rate=after.subtract(before).abs().movePointRight(2).divide(before,2,RoundingMode.HALF_UP);
    return " ("+rate.stripTrailingZeros().toPlainString().replace(".",t(",","."))+"%)";
  }
  private String trend(BigDecimal x,BigDecimal y) {
    return y.compareTo(x)>0?t(" tăng "," increased "):y.compareTo(x)<0?t(" giảm "," decreased "):t(" giữ nguyên "," stayed at ");
  }
  private String unit(BigDecimal cost) {
    if (cost.stripTrailingZeros().scale()<=0) return report.money(cost);
    return java.text.NumberFormat.getNumberInstance(Locale.forLanguageTag(t("vi-VN","en-US"))).format(cost)+" ₫";
  }
  List<CopilotFactDto> analyze(Map<String,Object> deal,LocalDate end) {
    var a=CommercialReport.map(deal.get("previousSentProposal"));
    var b=CommercialReport.map(deal.get("lastSentProposal"));
    BigDecimal x=number(a.get("fee")),y=number(b.get("fee"));
    if (x==null || y==null) {
      add("missing",t("Cần hai đề xuất đã gửi có mức phí để so sánh.","Two published proposals with fees are needed."));
      return facts;
    }
    if (x.compareTo(y)!=0)
      add("amounts",t("Thù lao ","Fee ")+report.money(x)+" → "+report.money(y)+".");
    add("fee",t("Thù lao","Fee")+trend(x,y)+(x.compareTo(y)==0?report.money(y):report.money(y.subtract(x).abs())+percent(x,y))+".");
    var priorTargets = KpiMetrics.targets(a);
    var nextTargets = KpiMetrics.targets(b);
    if (priorTargets.size() > 1 || nextTargets.size() > 1) {
      var metrics = new java.util.LinkedHashSet<>(priorTargets.keySet());
      metrics.addAll(nextTargets.keySet());
      for (String type : metrics) {
        var before = priorTargets.get(type);
        var after = nextTargets.get(type);
        if (before == null || after == null) {
          add("target_"+type, type + (before == null ? t(" thêm ", " added ") + after : t(" bỏ ", " removed ") + before));
          continue;
        }
        var oldCost = x.divide(before, MathContext.DECIMAL128);
        var newCost = y.divide(after, MathContext.DECIMAL128);
        String change = percent(before,after);
        if (after.compareTo(before) < 0) change = change.replace("(", "(-");
        if (after.compareTo(before) > 0) change = change.replace("(", "(+");
        add("target_"+type, type+" "+before+" → "+after+change
            +t(". Chi phí mỗi đơn vị ", ". Cost per unit ")+unit(oldCost)+" → "+unit(newCost)+".");
      }
    } else {
      var k=number(a.get("kpiTarget"));
      var l=number(b.get("kpiTarget"));
      if (k!=null && l!=null && k.signum()>0 && l.signum()>0 && a.get("kpiType")!=null
          && !"NONE".equals(a.get("kpiType")) && Objects.equals(a.get("kpiType"),b.get("kpiType"))) {
        String metric="VIEWS".equals(a.get("kpiType"))?t("lượt xem","view"):t("đơn vị KPI","KPI unit");
        add("target","KPI"+trend(k,l)+(k.compareTo(l)==0?k.toPlainString():k.stripTrailingZeros().toPlainString()+" → "+l.stripTrailingZeros().toPlainString()+percent(k,l))+
            (k.compareTo(l)==0 && y.compareTo(x)>0?t(" dù phí tăng."," despite a higher fee."):"."));
        var old=x.divide(k,MathContext.DECIMAL128);
        var now=y.divide(l,MathContext.DECIMAL128);
        if (k.compareTo(l)==0 && y.compareTo(x)>0) {
          add("tradeoff",t("Tổng phí tăng nhưng mục tiêu KPI không tăng.","The higher fee comes with no increase in the KPI target."));
        } else if (now.compareTo(old)<0) {
          add("tradeoff",t("Mỗi "+metric+" cam kết có chi phí thấp hơn"+(y.compareTo(x)>0?", nhưng cần thêm ngân sách.":"."),
              "Each committed "+metric+" costs less"+(y.compareTo(x)>0?", but total spend would rise.":".")));
        } else if (now.compareTo(old)>0) {
          add("tradeoff",t("Mỗi "+metric+" cam kết tốn nhiều hơn"+(y.compareTo(x)<0?" dù tổng phí giảm.":"."),
              "Each committed "+metric+" costs more"+(y.compareTo(x)<0?" despite the lower fee.":".")));
        }
        add("efficiency",t("Chi phí mỗi ","Cost per ")+metric+trend(old,now)
            +(old.compareTo(now)==0?unit(now):unit(old)+" → "+unit(now)+percent(x.multiply(l),y.multiply(k)))+". "
            +t("Đây là KPI cam kết, kết quả thực tế có thể khác.","Actual performance may differ from this target."));
      } else add("no_kpi",t("Thiếu KPI dương cùng đơn vị nên chưa thể so sánh hiệu quả theo KPI.",
          "Comparable positive KPI targets are unavailable."));
    }
    if (!Objects.equals(a.get("terms"),b.get("terms")))
      add("terms",t("Điều khoản đã đổi. Hãy đối chiếu phạm vi công việc, thanh toán và quyền sử dụng nội dung.",
          "Terms changed. Review scope, payment and content rights."));
    if (a.get("deliverables") instanceof JsonNode prior && b.get("deliverables") instanceof JsonNode current) {
      var formats=new HashSet<String>();
      int before=quantity(prior,formats),after=quantity(current,formats);
      if (before>0 && after>0 && (before!=after || formats.size()>1)) {
        add("volume",t("Số ấn phẩm ","Deliverables ")+before+" → "+after+t(". Phí trung bình ",". Average fee ")
            +unit(x.divide(BigDecimal.valueOf(before),MathContext.DECIMAL128))+" → "
            +unit(y.divide(BigDecimal.valueOf(after),MathContext.DECIMAL128))
            +(formats.size()>1?t(". Khác định dạng nên chỉ tham khảo.",". Formats differ, so averages are indicative."):"."));
      }
      LocalDate from=lastDate(prior),to=lastDate(current);
      if (from!=null && to!=null && !from.equals(to)) {
        long days=ChronoUnit.DAYS.between(from,to);
        add("deadline",(days>0?t("Hạn cuối lùi ","Final deadline moved later by "):t("Hạn cuối sớm hơn ","Final deadline moved earlier by "))
            +Math.abs(days)+t(" ngày."," days.")+(end==null?"":to.isAfter(end)?t(" Vượt ngày kết thúc chiến dịch."," Beyond campaign end."):
              t(" Số ngày còn lại đến cuối chiến dịch "," Days before campaign end ")+ChronoUnit.DAYS.between(to,end)+"."));
      }
      if (hasReducedRevisionLimit(current,prior)) {
        add("rounds",t("Ít vòng sửa hơn có thể hạn chế khả năng điều chỉnh nội dung.","Fewer revision rounds may limit content changes."));
      }
    }
    facts.sort(Comparator.comparingInt(f->f.id().equals("tradeoff")?0:1));
    return facts;
  }
  private static boolean hasReducedRevisionLimit(JsonNode current,JsonNode prior) {
      for (JsonNode item:current) {
        int min=Integer.MAX_VALUE;
        if (!item.hasNonNull("maxRevisionRounds")) continue;
        for (JsonNode previous:prior) {
          if (item.path("creatorId").equals(previous.path("creatorId")) && item.path("contentType").equals(previous.path("contentType"))
              && previous.hasNonNull("maxRevisionRounds")) {
            min=Math.min(min,previous.get("maxRevisionRounds").asInt());
          }
        }
        if (min!=Integer.MAX_VALUE && item.get("maxRevisionRounds").asInt()<min) return true;
      }
      return false;
  }
  private static int quantity(JsonNode items,Set<String> formats) {
    int total=0;
    for (JsonNode i:items) { total+=i.path("quantity").asInt(); formats.add(i.path("contentType").asText()); }
    return total;
  }
  private static LocalDate lastDate(JsonNode items) {
    LocalDate result=null;
    for (JsonNode i:items) if (i.hasNonNull("dueAt")) {
      JsonNode due=i.get("dueAt");
      var date=(due.isNumber()?Instant.ofEpochSecond(due.asLong()):Instant.parse(due.asText()))
          .atZone(ZoneId.of("Asia/Ho_Chi_Minh")).toLocalDate();
      if (result==null || result.isBefore(date)) result=date;
    }
    return result;
  }
}
