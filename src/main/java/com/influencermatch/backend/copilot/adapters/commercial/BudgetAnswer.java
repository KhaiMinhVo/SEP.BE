package com.influencermatch.backend.copilot.adapters.commercial;

import static com.influencermatch.backend.copilot.adapters.commercial.CommercialIntentResolver.*;

import com.influencermatch.backend.copilot.dto.*;
import com.influencermatch.backend.copilot.registry.CopilotEvidence;
import java.math.BigDecimal;
import java.util.Locale;

final class BudgetAnswer {
  private final CopilotEvidence evidence;
  private final boolean en;

  BudgetAnswer(CopilotEvidence evidence) {
    this.evidence = evidence;
    this.en = "en".equals(evidence.context().locale());
  }

  private String t(String vi, String english) { return en ? english : vi; }

  static String metric(String q) {
    if (has(q,"thanh toan","paid","actual spend","chi thuc te")) return "paid";
    if (has(q,"cho ky","pending","awaiting","to be signed")) return "pending_signature_budget";
    if (has(q,"da ky","ghi nhan","signed","recorded")) return "signed_or_recorded_budget";
    if (has(q,"thuong luong","dam phan","negotiating","under negotiation")) return "negotiating_budget";
    if (has(q,"cam ket","committed","commitments")) return "committed_budget";
    if (has(q,"de moi","gui loi moi","moi creator","moi toi da","toi da de gui","moi voi phi","moi voi muc phi","maximum fee","invite","invitation")) return "available_to_invite";
    if (has(q,"tong ngan sach","ngan sach tong","total budget","total campaign budget")) return "total_budget";
    return "remaining_budget";
  }

  private BigDecimal amount(String id) {
    for (var f : evidence.facts()) {
      if (id.equals(f.id()) && f.value()!=null && "VND".equals(f.unit())) return new BigDecimal(f.value());
    }
    return null;
  }

  private String money(BigDecimal value) {
    String digits=String.format(Locale.US,"%,.0f",value);
    return en ? "₫"+digits : digits.replace(',','.')+" ₫";
  }

  boolean verified(String claims, java.util.List<String> ids) {
    String[] pairs=claims.split("[|]",-1);
    if (pairs.length!=ids.size()) return false;
    for (int i=0;i<pairs.length;i++) {
      String id=ids.get(i);
      var value=amount(id);
      if (value==null || !(id+"="+value.toPlainString()).equals(pairs[i].trim())) return false;
    }
    return true;
  }

  String answer(String question) {
    String q=fold(question);
    if ("BUDGET_EXPLANATION".equals(evidence.intent().name())) return explain(question);
    String id=metric(q);
    if (id.equals("paid")) return t("Chưa có dữ liệu thanh toán thực tế. Khoản đã cam kết hoặc đã ký chưa chứng minh đã thanh toán.",
        "Actual payment data is unavailable. Commitments and signatures do not prove payment.");
    BigDecimal value=amount(id);
    if (value!=null && id.equals("remaining_budget") && has(q,"tong hop","tong quan","overview","summary","breakdown")
        && amount("total_budget")!=null && amount("committed_budget")!=null)
      return t("Tổng ngân sách là ","Total budget is ")+money(amount("total_budget"))
          +t(", đã cam kết ",", committed ")+money(amount("committed_budget"))
          +t(", còn để chốt ",", available to confirm ")+money(value)+".";
    if (value==null) {
      String label=evidence.facts().stream().filter(f->id.equals(f.id())).map(CopilotFactDto::label)
          .findFirst().orElse(t("ngân sách","budget"));
      return t("Chưa có dữ liệu về ","No data available for ")+label.toLowerCase(Locale.ROOT)+".";
    }
    String n=money(value);
    boolean zero=value.signum()==0;
    return switch(id) {
      case "pending_signature_budget" -> zero
          ? t("Hiện không có khoản phí nào đang chờ ký hợp đồng (0 ₫).","No fees are awaiting signature (₫0).")
          : t("Phí đang chờ ký hợp đồng là ","Fees awaiting signature total ")+n+".";
      case "committed_budget" -> zero ? t("Chiến dịch chưa phát sinh cam kết nào (0 ₫).","No fees are committed (₫0).")
          : t("Chiến dịch đã cam kết ","The campaign has committed ")+n+".";
      case "available_to_invite" -> t("Mức phí tối đa cho một lời mời là ","The maximum fee per invitation is ")+money(value.max(BigDecimal.ZERO))+".";
      case "signed_or_recorded_budget" -> t("Tổng phí đã ký hoặc ghi nhận là ","Signed or recorded fees total ")+n+".";
      case "negotiating_budget" -> t("Tổng phí đang thương lượng là ","Fees under negotiation total ")+n+".";
      case "total_budget" -> t("Tổng ngân sách chiến dịch là ","The total campaign budget is ")+n+".";
      default -> value.signum()<0 ? t("Cam kết vượt ngân sách ","Commitments exceed the budget by ")+money(value.abs())+"."
          : t("Bạn còn ","You have ")+n+t(" để xác nhận hợp tác."," left to confirm collaborations.");
    };
  }

  String explain(String first) {
    var remaining=amount("remaining_budget");
    var invite=amount("available_to_invite");
    var pending=amount("pending_signature_budget");
    String why=t("Ngân sách để chốt đã trừ cả phí chờ ký. Ngân sách để mời chỉ trừ khoản đã ký hoặc ghi nhận.",
        "Confirmation reserves fees pending signature. The invitation limit only deducts signed or recorded fees.");
    if (remaining==null || invite==null) return why+" "+t("Chưa đủ số liệu để so sánh.","Some balances are unavailable.");
    String limits="remaining_budget".equals(first)
        ? t("Bạn có ","You have ")+money(remaining)+t(" để chốt và "," to confirm and ")+money(invite)+t(" để mời. "," to invite. ")
        : t("Bạn có ","You have ")+money(invite)+t(" để mời và "," to invite and ")+money(remaining)+t(" để chốt. "," to confirm. ");
    String fees=pending==null?"":t("Phí chờ ký là ","Pending fees total ")+money(pending)+". ";
    return ("pending_signature_budget".equals(first)?fees+limits:limits+fees)+why;
  }
}
