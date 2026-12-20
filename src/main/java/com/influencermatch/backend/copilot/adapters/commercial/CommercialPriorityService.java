package com.influencermatch.backend.copilot.adapters.commercial;

import static com.influencermatch.backend.copilot.adapters.commercial.CommercialIntentResolver.*;
import com.influencermatch.backend.cooperation.CommercialReadService.Candidate;
import com.influencermatch.backend.copilot.dto.CopilotSectionDto;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.math.BigDecimal;
import java.util.*;

final class CommercialPriorityService {
  private final CommercialReport report;
  private final Instant now;
  CommercialPriorityService(CommercialReport report,Instant now) {this.report=report; this.now=now;}
  private String t(String vi,String en) {return report.t(vi,en);}
  private record Task(int level,Instant deadline,String name,String description) {}
  String summarize(String question,List<Candidate> all,BigDecimal balance,List<CopilotSectionDto> sections) {
    String q=fold(question);
    List<Task> tasks=new ArrayList<>();
    var fmt=DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy").withZone(ZoneId.of("Asia/Ho_Chi_Minh"));
    for (var c:all) {
      boolean brand=Set.of("COUNTER","ACCEPTED","SIGN_BRAND","CONTRACT").contains(c.stage());
      boolean costly=!c.committed() && balance!=null && c.fee()!=null && c.fee().compareTo(balance)>0;
      if (has(q,"cho toi phan hoi","waiting for my response") && !Set.of("COUNTER","ACCEPTED").contains(c.stage())) continue;
      if (has(q,"hop dong nao","which contracts","chua the chuyen sang ban giao") && (!c.committed() || c.stage().equals("DELIVERY"))) continue;
      if (has(q,"loi moi nao","which invitations") && c.committed()) continue;
      var due=c.deadline();
      boolean urgent=due!=null && !due.isAfter(now.plus(Duration.ofHours(24)));
      boolean soon=due!=null && !due.isAfter(now.plus(Duration.ofHours(72)));
      int level=urgent?0:brand?1:soon || costly?2:3;
      if (has(q,"rui ro","risks") && !soon && !costly) continue;
      String description=switch(c.stage()) {
        case "SIGN_BRAND" -> t("Chờ bạn ký","Waiting for your signature");
        case "SIGN_CREATOR" -> t("Chờ Creator ký","Waiting for creator signature");
        case "CONTRACT" -> t("Kiểm tra tiến trình hợp đồng","Check contract progress");
        case "COUNTER" -> t("Bạn cần xem đề xuất mới","Review the counteroffer");
        case "ACCEPTED" -> t("Creator đã đồng ý, chờ bạn xác nhận","Creator accepted, review confirmation");
        case "DELIVERY" -> t("Theo dõi bàn giao","Monitor delivery");
        default -> t("Chờ Creator phản hồi","Waiting for creator response");
      };
      if (costly) description+=t(" · Thiếu "," · Short by ")+report.money(c.fee().subtract(balance));
      if (due!=null) description+=(due.isBefore(now)?t(" · Quá hạn "," · Overdue "):t(" · Hạn "," · Due "))+fmt.format(due)+" (VN)";
      tasks.add(new Task(level,due,c.label(),description));
    }
    if (tasks.isEmpty()) return t("Chưa thấy hồ sơ phù hợp cần chú ý.","No matching items require attention.");
    tasks.sort(Comparator.comparingInt(Task::level).thenComparing(Task::deadline,Comparator.nullsLast(Comparator.naturalOrder())));
    String[] levels={t("Cao","High"),t("Cần xử lý","Action needed"),t("Theo dõi","Monitor"),t("Bình thường","Normal")};
    sections.add(CopilotSectionDto.table(t("Ưu tiên CRM","CRM priorities"),
        List.of(t("Ưu tiên","Priority"),"Creator",t("Chi tiết","Details")),
        tasks.stream().map(a->List.of(levels[a.level()],a.name(),a.description())).toList()));
    return t("Số hồ sơ cần chú ý ","Items needing attention ")+tasks.stream().filter(a->a.level()<3).count()
        +t(" trên "," of ")+tasks.size()+".\n"+tasks.stream().limit(3).map(a->levels[a.level()]+" · "+a.name()+" — "+a.description())
            .collect(java.util.stream.Collectors.joining("\n"));
  }
}
