package com.influencermatch.backend.copilot.adapters.commercial;

import com.fasterxml.jackson.databind.JsonNode;
import com.influencermatch.backend.copilot.dto.CopilotSectionDto;
import java.math.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;

final class ProposalComparison {
  private final CommercialReport report;
  private final Map<String,String> channels=new HashMap<>();
  private static final ZoneId ZONE=ZoneId.of("Asia/Ho_Chi_Minh");

  ProposalComparison(CommercialReport report, Map<String,Object> deal) {
    this.report=report;
    for (Object raw:(List<?>)deal.getOrDefault("channels",List.of())) {
      var channel=CommercialReport.map(raw);
      channels.put(channel.get("creatorId").toString(),channel.get("platform")+" @"+channel.get("username"));
    }
  }

  private String t(String vi,String en) { return report.t(vi,en); }

  String author(Map<String,Object> p) {
    return "OFFER".equals(p.get("kind"))?t("Thương hiệu","Brand"):t("Nhà sáng tạo","Creator");
  }

  private String number(BigDecimal n) {
    return n==null?"—":String.format(Locale.forLanguageTag(t("vi-VN","en-US")),"%,.0f",n);
  }

  private void metric(List<List<String>> rows,String label,BigDecimal x,BigDecimal y,boolean fee) {
    if (x==null && y==null || x!=null && y!=null && x.compareTo(y)==0) return;
    String delta="";
    if (x!=null && y!=null) {
      BigDecimal d=y.subtract(x);
      delta=" ("+(d.signum()>0?"+":"")+(fee?report.money(d):number(d));
      if (x.signum()!=0) delta+=", "+d.movePointRight(2).divide(x,2,RoundingMode.HALF_UP)
          .stripTrailingZeros().toPlainString().replace(".",t(",","."))+"%";
      delta+=")";
    }
    rows.add(List.of(label,fee?report.money(x):number(x),(fee?report.money(y):number(y))+delta));
  }

  private Map<String,JsonNode> items(Map<String,Object> p) {
    Map<String,JsonNode> result=new LinkedHashMap<>();
    Map<String,Integer> counts=new HashMap<>();
    if (!(p.get("deliverables") instanceof JsonNode items)) return result;
    for (JsonNode item:items) {
      String channel=item.path("creatorId").asText();
      result.put(channel+"#"+counts.merge(channel,1,Integer::sum),item);
    }
    return result;
  }

  private String display(JsonNode n,String key) {
    if (n==null || !n.hasNonNull(key)) return "—";
    JsonNode value=n.get(key);
    if (value.isArray()) {
      StringJoiner join=new StringJoiner(" · ");
      value.forEach(v->join.add(v.asText()));
      return join.toString();
    }
    if (key.equals("dueAt")) return date(value).format(DateTimeFormatter.ofPattern(t("dd/MM/yyyy HH:mm","MMM d, yyyy HH:mm"),Locale.ENGLISH));
    return value.asText();
  }

  private ZonedDateTime date(JsonNode value) {
    return (value.isNumber()?Instant.ofEpochSecond(value.asLong()):Instant.parse(value.asText())).atZone(ZONE);
  }

  private BigDecimal num(Object n) { return n==null?null:new BigDecimal(n.toString()); }

  private List<List<String>> changes(Map<String,Object> a,Map<String,Object> b) {
    List<List<String>> rows=new ArrayList<>();
    metric(rows,t("Thù lao","Fee"),num(a.get("fee")),num(b.get("fee")),true);
    if (Objects.equals(a.get("kpiType"),b.get("kpiType")))
      metric(rows,"KPI · "+Objects.toString(b.get("kpiType"),"—"),num(a.get("kpiTarget")),num(b.get("kpiTarget")),false);
    else rows.add(List.of("KPI",Objects.toString(a.get("kpiType"),"—")+" "+number(num(a.get("kpiTarget"))),
        Objects.toString(b.get("kpiType"),"—")+" "+number(num(b.get("kpiTarget")))));
    if (!Objects.equals(a.get("terms"),b.get("terms")))
      rows.add(List.of(t("Điều khoản","Terms"),Objects.toString(a.get("terms"),"—"),Objects.toString(b.get("terms"),"—")));
    var before=items(a);
    var after=items(b);
    Set<String> keys=new LinkedHashSet<>(before.keySet());
    keys.addAll(after.keySet());
    var fields=List.of("contentType","quantity","dueAt","acceptanceChecklist","maxRevisionRounds");
    var labels=List.of(t("Định dạng","Format"),t("Số lượng","Quantity"),t("Hạn giao","Due"),
        t("Tiêu chí","Checklist"),t("Vòng sửa","Revisions"));
    for (var key:keys) {
      var x=before.get(key);
      var y=after.get(key);
      String[] parts=key.split("#");
      String prefix=channels.getOrDefault(parts[0],t("Kênh","Channel"))+" #"+parts[1]+" · ";
      for (int i=0;i<fields.size();i++) {
        String field=fields.get(i);
        String old=display(x,field), current=display(y,field);
        if (old.equals(current)) continue;
        if ("dueAt".equals(field) && x!=null && y!=null && x.hasNonNull(field) && y.hasNonNull(field)) {
          long days=ChronoUnit.DAYS.between(date(x.get(field)).toLocalDate(),date(y.get(field)).toLocalDate());
          if (days!=0) current+=" ("+(days>0?"+":"")+days+t(" ngày)"," days)");
        }
        rows.add(List.of(prefix+labels.get(i),old,current));
      }
    }
    return rows;
  }

  String current(Map<String,Object> p,String field,List<CopilotSectionDto> sections) {
    if ("kpi".equals(field)) return p.get("kpiTarget")==null?t("Chưa có KPI cam kết.","No KPI commitment.")
        : "KPI · "+p.get("kpiType")+" "+number(num(p.get("kpiTarget")));
    if ("terms".equals(field)) return Objects.toString(p.get("terms"),t("Chưa có điều khoản.","Terms unavailable."));
    if ("due".equals(field) || "items".equals(field)) {
      var rows=items(p).values().stream().map(i->List.of(display(i,"contentType"),display(i,"quantity"),display(i,"dueAt"))).toList();
      if (rows.isEmpty()) return t("Chưa có thông tin ấn phẩm.","No deliverable data.");
      sections.add(CopilotSectionDto.table(t("Ấn phẩm","Deliverables"),
          List.of(t("Định dạng","Format"),t("Số lượng","Quantity"),t("Hạn giao","Due")),rows));
      return rows.stream().limit(3).map(r->r.getFirst()+" × "+r.get(1)+" · "+r.getLast()).collect(java.util.stream.Collectors.joining("\n"));
    }
    return p.get("fee")==null?t("Chưa có dữ liệu phí.","Fee unavailable."):
        author(p)+t(" đã đề xuất "," proposed ")+report.money(num(p.get("fee")))+".";
  }

  private boolean matches(String label,String field) {
    return switch(field) {
      case "fee" -> label.equals(t("Thù lao","Fee"));
      case "kpi" -> label.startsWith("KPI");
      case "due" -> label.endsWith(t("Hạn giao","Due"));
      case "terms" -> label.equals(t("Điều khoản","Terms"));
      case "items" -> label.contains(" #");
      default -> true;
    };
  }

  String diff(List<Map<String,Object>> sent,List<CopilotSectionDto> sections,String field) {
    if (sent.size()<2) return t("Mới có một đề xuất đã gửi.","Only one proposal has been sent.");
    var a=sent.get(sent.size()-2);
    var b=sent.getLast();
    var rows=changes(a,b).stream().filter(r->matches(r.getFirst(),field)).toList();
    if (rows.isEmpty() && !field.isEmpty()) return t("Mục này không thay đổi giữa hai bản đã gửi.","This field has not changed between the two sent versions.");
    if (rows.isEmpty()) return t("Hai bản đã gửi có cùng nội dung.","The two published versions have identical content.");
    sections.add(CopilotSectionDto.table(t("Thay đổi","Changes"),
        List.of(t("Nội dung","Field"),"#"+a.get("revision"),"#"+b.get("revision")),rows));
    String summary=rows.stream().limit(3).map(r->{
      if (r.getFirst().equals(t("Điều khoản","Terms"))) return t("Điều khoản đã thay đổi.","Terms changed.");
      return r.getFirst()+" "+r.get(1)+" → "+r.getLast();
    }).collect(java.util.stream.Collectors.joining("\n"));
    return (field.isEmpty()?author(b)+t(" đã thay đổi "," changed ")+rows.size()+t(" mục."," fields.")+"\n":"")+summary;
  }

  void timeline(List<Map<String,Object>> sent,List<CopilotSectionDto> sections) {
    List<List<String>> rows=new ArrayList<>();
    Map<String,Object> previous=null;
    for (var p:sent) {
      String detail=t("Đề xuất đầu tiên","Initial offer");
      if (previous!=null) {
        var fields=changes(previous,p).stream().map(row->row.getFirst()).distinct().toList();
        detail=fields.isEmpty()?t("Không đổi","Unchanged"):String.join(", ",fields);
      }
      rows.add(List.of("#"+p.get("revision")+" · "+author(p),detail,report.money(num(p.get("fee")))));
      previous=p;
    }
    sections.add(CopilotSectionDto.table(t("Lịch sử thương lượng","Negotiation history"),
        List.of(t("Người gửi","Sender"),t("Nội dung","Change"),t("Phí","Fee")),rows));
  }
}