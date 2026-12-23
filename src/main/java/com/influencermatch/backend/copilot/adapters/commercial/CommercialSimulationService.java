package com.influencermatch.backend.copilot.adapters.commercial;

import static com.influencermatch.backend.copilot.adapters.commercial.CommercialIntentResolver.*;
import com.influencermatch.backend.cooperation.CommercialReadService.*;
import com.influencermatch.backend.copilot.dto.CopilotSectionDto;
import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Collectors;
import java.util.regex.Pattern;

final class CommercialSimulationService {
  private final CommercialReport report;
  CommercialSimulationService(CommercialReport report) { this.report=report; }
  private String t(String vi,String en) { return report.t(vi,en); }
  private String money(BigDecimal n) { return report.money(n); }
  private record Option(int size,List<Candidate> group,BigDecimal cost) {}
  private String scope(List<Candidate> group) {
    String volume=group.stream().allMatch(c->c.quantity()>0)?
        group.stream().mapToInt(Candidate::quantity).sum()+t(" ấn phẩm"," items"):"—";
    if (group.stream().anyMatch(c -> c.targets().size() > 1)) {
      var totals = new java.util.TreeMap<String,BigDecimal>();
      for (var c : group) {
        if (c.targets().isEmpty() && c.kpiType()!=null && c.target()!=null) totals.merge(c.kpiType(),c.target(),BigDecimal::add);
        else c.targets().forEach((key,n) -> totals.merge(key,n,BigDecimal::add));
      }
      return volume+" · "+totals.entrySet().stream()
          .map(entry -> entry.getValue().stripTrailingZeros().toPlainString()+" "+entry.getKey())
          .collect(java.util.stream.Collectors.joining(" · "));
    }
    var type=group.getFirst().kpiType();
    if(type==null || type.equals("NONE") || !group.stream().allMatch(c->type.equals(c.kpiType())
        && c.target()!=null && c.target().signum()>0)) return volume+t(" · KPI chưa thể cộng"," · KPI total unavailable");
    return volume+" · "+group.stream().map(Candidate::target).reduce(BigDecimal.ZERO,BigDecimal::add)
        .stripTrailingZeros().toPlainString()+" "+type;
  }
  private String labels(List<Candidate> group) {
    return group.stream().map(Candidate::label).collect(Collectors.joining(", "));
  }
  private static String normalize(String s) { return fold(s).replaceFirst("^@",""); }

  String simulate(String question,List<Candidate> all,List<UUID> ids,BigDecimal remaining,
      BigDecimal invite,List<Offer> offers,List<CopilotSectionDto> sections) {
    String q=fold(question);
    var matches=new LinkedHashMap<UUID,Candidate>();
    Map<String,List<Candidate>> aliases=new HashMap<>();
    for (var item:all) {
      var names=new HashSet<String>();
      for (String handle:item.handles()) {
        names.add("@"+normalize(handle));
        names.add(normalize(handle));
      }
      for (String name:item.names()) names.add(normalize(name));
      for (String name:names) if (!name.isBlank()) aliases.computeIfAbsent(name,key->new ArrayList<>()).add(item);
    }
    var keys=aliases.keySet().stream().sorted(Comparator.comparingInt(String::length).reversed()).toList();
    for (String key:keys) {
      var pattern=Pattern.compile("(?<![a-z0-9_@])"+Pattern.quote(key)+"(?![a-z0-9_])");
      if (!pattern.matcher(q).find()) continue;
      var found=aliases.get(key);
      if (found.size()>1) return t("Tên trùng khớp nhiều lời mời. Hãy tích chọn đúng hồ sơ: ",
          "Several invitations match. Select the intended record: ")+labels(found);
      var item=found.getFirst();
      matches.put(item.id(),item);
      q=pattern.matcher(q).replaceAll(" # ");
    }
    if (q.contains("@") || q.matches(".*(?:chot|chon|voi|confirm|with|select) +[^#?,]+(?:,| va | and ) +#.*")
        || q.matches(".*# *(?:,|va |and ) *(?!#)[a-z0-9_].*"))
      return t("Chưa xác định đủ các tên. Hãy tích chọn đúng lời mời trên CRM.","Some names could not be matched. Select the invitations in CRM.");
    boolean named=!matches.isEmpty();
    if (!named && has(q,"chot ","ky voi ","ky hop dong voi ","confirm ","sign with ") && !has(q,"tat ca","nhom","da chon","creator nay","nhung creator","which","these","selected","all ","them","chot ho","chot thi"))
      return t("Hãy xác định Creator bằng @username hoặc tích chọn lời mời.","Use @username or select the invitation.");
    boolean everyone=has(q,"nhung creator nao","which creators","tat ca","all creators","all deals","all invitations");
    if (!named) for (var item:all)
      if (ids.contains(item.id()) || ids.isEmpty() && everyone && !item.committed()) matches.put(item.id(),item);
    if (matches.isEmpty() || !named && !ids.isEmpty() && matches.size()!=ids.size())
      return t("Hãy chọn lại các lời mời còn hiệu lực và có đề xuất đã gửi.","Select active invitations with published proposals.");
    var group=new ArrayList<>(matches.values());
    if (remaining==null || group.stream().anyMatch(c->c.fee()==null))
      return t("Thiếu ngân sách hoặc phí để mô phỏng.","Missing budget or fee data.");
    var fresh=group.stream().filter(c->!c.committed()).toList();
    var total=fresh.stream().map(Candidate::fee).reduce(BigDecimal.ZERO,BigDecimal::add);
    var left=remaining.subtract(total);
    var details=group.stream().map(c->List.of(c.label(),money(c.fee()),c.committed()?t("Đã cam kết","Already committed"):
        switch(c.stage()) {
          case "ACCEPTED" -> t("Chờ xác nhận","Awaiting confirmation");
          case "COUNTER" -> t("Cần xem đề xuất mới","Review counteroffer");
          default -> t("Chờ Creator đồng ý","Waiting for acceptance");
        })).toList();
    sections.add(CopilotSectionDto.table(t("Nhóm được xét","Selected group"),
        List.of("Creator",t("Phí","Fee"),t("Trạng thái","Status")),details));
    String result=labels(group)+" · "+scope(group)+t(". Phí cam kết mới ",". New commitments ")+money(total)
        +(left.signum()<0?t(", thiếu ",", short by "):t(", dự kiến còn ",", projected balance "))+money(left.abs())+". ";
    if (group.size()>10) result+=t("Chọn tối đa 10 hồ sơ để so sánh tổ hợp. ","Select up to 10 deals to compare combinations. ");
    else if (!fresh.isEmpty() && (left.signum()<0 || has(q,"phuong an","combinations"))) {
      List<Option> options=new ArrayList<>();
      for (int mask=1;mask<(1<<fresh.size());mask++) {
        var subset=new ArrayList<Candidate>();
        for (int i=0;i<fresh.size();i++) if ((mask & (1<<i))!=0) subset.add(fresh.get(i));
        var cost=subset.stream().map(Candidate::fee).reduce(BigDecimal.ZERO,BigDecimal::add);
        if (cost.compareTo(remaining)<=0 && subset.size()<fresh.size()) options.add(new Option(subset.size(),subset,cost));
      }
      var rows=options.stream().sorted(Comparator.comparingInt(Option::size).reversed().thenComparing(Option::cost))
          .limit(5).map(o->List.of(labels(o.group()),money(o.cost()),money(remaining.subtract(o.cost())),scope(o.group()))).toList();
      if (!rows.isEmpty()) {
        sections.add(CopilotSectionDto.table(t("Phương án trong ngân sách","Affordable groups"),
            List.of("Creator",t("Tổng phí","Fees"),t("Còn lại","Balance"),t("Khối lượng","Scope")),rows));
        result+=t("Một phương án vừa ngân sách là ","One affordable group is ")+rows.getFirst().getFirst()+". ";
      } else if (left.signum()<0) result+=t("Không có nhóm nào vừa ngân sách. ","No group fits this budget. ");
    }
    if (left.signum()>=0 && invite!=null) {
      var projected=invite.subtract(total);
      for (var c:group) if (c.pendingSignature()) projected=projected.subtract(c.fee());
      var risks=new ArrayList<List<String>>();
      int safe=0;
      for (var o:offers) if (!matches.containsKey(o.id())) {
        var over=o.fee().subtract(projected);
        if (over.signum()>0) risks.add(List.of(o.creator(),money(o.fee()),money(over)));
        else safe++;
      }
      result+=t("Sau khi ký, dự kiến còn ","After signing, projected invitation budget ")+money(projected)
          +t(" để mời. Nguy cơ hết hạn ",". Invitations at risk ")+risks.size()
          +(risks.isEmpty()?"":" ("+risks.stream().limit(3).map(r->r.getFirst()+" +"+r.getLast()).collect(Collectors.joining(", "))+")")
          +t(". Trong ngân sách ",". Within budget ")+safe+". ";
      if (!risks.isEmpty()) sections.add(CopilotSectionDto.table(t("Nguy cơ hết hạn","At risk"),
          List.of("Creator",t("Phí","Fee"),t("Vượt","Excess")),risks));
    }
    return result+t("Cần kiểm tra điều kiện xác nhận từng hồ sơ.","Check each deal’s confirmation requirements.");
  }
}
