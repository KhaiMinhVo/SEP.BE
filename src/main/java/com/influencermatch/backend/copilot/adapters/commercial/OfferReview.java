package com.influencermatch.backend.copilot.adapters.commercial;

import com.fasterxml.jackson.databind.JsonNode;
import com.influencermatch.backend.copilot.dto.*;
import java.math.*;
import java.util.*;
import static com.influencermatch.backend.copilot.adapters.commercial.CommercialReport.map;

record OfferReview(CommercialReport report, CommercialPortalReads reads) {
  private String t(String vi,String en) {return report.t(vi,en);}

  static List<Map<String,Object>> sent(Map<String,Object> history) {
    return ((List<?>)history.getOrDefault("proposals",List.of())).stream().map(CommercialReport::map)
        .filter(p->p.get("sentAt")!=null).toList();
  }

  String baseline(Map<String,Object> deal, Map<String,Object> history) {
    var sent=sent(history);
    if (sent.size()<2) return t("Cần hai đề xuất đã gửi để so sánh.","Two published proposals are needed.");
    var pair=new HashMap<>(deal);
    pair.put("previousSentProposal",sent.getFirst());
    pair.put("lastSentProposal",sent.getLast());
    var comparison=new ProposalComparison(report,deal);
    comparison.diff(List.of(sent.getFirst(),sent.getLast()),report.sections(),"");
    comparison.timeline(sent,report.sections());
    return t("So với đề xuất đầu tiên. ","Compared with the initial proposal. ")+analysis(pair);
  }

  String analysis(Map<String,Object> deal) {
    var facts=new NegotiationAnalysisService(report,"").analyze(deal,null);
    report.sections().add(CopilotSectionDto.list(t("Phân tích","Analysis"),facts.stream().map(CopilotFactDto::value).toList()));
    return String.join(" ",facts.stream().limit(3).map(CopilotFactDto::value).toList());
  }

  private static String rateFormat(String format) {
    String value = format.strip();
    return value.equalsIgnoreCase("Video đánh giá") || value.equalsIgnoreCase("Video review")
        ? "REVIEW" : value;
  }

  String rate(Map<String,Object> deal) {
    return rate(deal, false);
  }

  String rate(Map<String,Object> deal, boolean singleItemOnly) {
    var p=map(deal.get("lastSentProposal"));
    String missing=t("Chưa có bảng giá tương ứng đủ rõ để so sánh.","No unambiguous matching rate is available.");
    if (!(p.get("fee") instanceof BigDecimal fee) || !"VND".equals(p.get("currency"))
        || !(p.get("deliverables") instanceof JsonNode items) || !items.isArray() || items.isEmpty()) return missing;
    BigDecimal base=BigDecimal.ZERO;
    var rows=new ArrayList<List<String>>();
    for (var item:items) {
      var channel=((List<?>)deal.getOrDefault("channels",List.of())).stream().map(CommercialReport::map)
          .filter(c->item.path("creatorId").asText().equals(String.valueOf(c.get("creatorId")))).findFirst().orElse(Map.of());
      int quantity=item.path("quantity").asInt();
      if (!(channel.get("creatorId") instanceof UUID id) || quantity<=0 || (singleItemOnly && (quantity!=1 || items.size()!=1)) || !reads.verified(id)) return missing;
      var cards=reads.cards(id).stream().filter(card->card.priceVnd()>0
          && !"COMBO".equalsIgnoreCase(card.format()) && !"MULTI_PLATFORM".equalsIgnoreCase(card.platform())
          && String.valueOf(channel.get("platform")).equalsIgnoreCase(card.platform())
          && rateFormat(item.path("contentType").asText()).equalsIgnoreCase(card.format())).toList();
      if (cards.size()!=1) return missing;
      var card=cards.getFirst();
      BigDecimal amount=BigDecimal.valueOf(card.priceVnd()).multiply(BigDecimal.valueOf(quantity));
      base=base.add(amount);
      rows.add(List.of(card.platform()+" · "+card.format(),String.valueOf(quantity),report.money(amount)));
    }
    report.sections().add(CopilotSectionDto.table(t("Giá tham chiếu","Reference price"),
        List.of(t("Định dạng","Format"),t("Số lượng","Quantity"),"VND"),rows));
    var diff=fee.subtract(base);
    String pct=diff.abs().movePointRight(2).divide(base,2,RoundingMode.HALF_UP).stripTrailingZeros()
        .toPlainString().replace(".",t(",","."));
    return t("Phí ","Fee ")+report.money(fee)+(diff.signum()==0?t(" bằng "," matches "):
        (diff.signum()>0?t(" cao hơn "," is above "):t(" thấp hơn "," is below ")))
        +t("giá tham chiếu ","the reference of ")+report.money(base)
        +(diff.signum()==0?"":t(", chênh ",", by ")+report.money(diff.abs())+" ("+pct+"%)")
        +t(". Tạm tính một gói mỗi ấn phẩm. Hãy đối chiếu phạm vi và quyền sử dụng.",
           ". Assumes one package per item. Check scope and usage rights.");
  }
}
