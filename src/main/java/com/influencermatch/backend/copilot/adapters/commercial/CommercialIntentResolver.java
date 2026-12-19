package com.influencermatch.backend.copilot.adapters.commercial;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

final class CommercialIntentResolver {
  private CommercialIntentResolver() {}
  static String fold(String text) {
    return Normalizer.normalize(text.toLowerCase(Locale.ROOT),Normalizer.Form.NFD)
        .replaceAll("\\p{M}","").replace('đ','d').replaceAll("\\s+"," ").trim();
  }
  private static boolean has(String q, String... words) {
    for (var word : words) if (q.contains(word)) return true;
    return false;
  }
  static boolean inviting(String q) {
    return has(fold(q),"gui loi moi","moi voi","de moi","gui de xuat","send an invitation","invite","send offer");
  }
  static String resolve(String text) {
    String q=fold(text);
    if (has(q,"ly do het han","tai sao het han","why did","why has") && has(q,"het han","expire")) return "NEXT_ACTION";
    if (has(q,"het han","expiry","expire","expiring")) return "EXPIRY_RISK";
    if (has(q,"lich su","thuong luong","dam phan","negotiation","history","bao nhieu lan","how many rounds")) return "NEGOTIATION_HISTORY";
    if (has(q,"ngan sach","budget") && has(q,"khac","difference","differ","tai sao","why")) return "BUDGET_INQUIRY";
    if (has(q,"thay doi","dieu chinh gi","so sanh","khac gi","changed","change","compare","difference","diff between")) return "PROPOSAL_DIFF";
    if (has(q,"ai ky","ai can ky","ai se ky","who needs to sign","who signs","who should sign")) return "CONTRACT_STATUS";
    if (has(q,"tiep theo","lam gi","next step","what should","what next")) return "NEXT_ACTION";
    boolean money=has(q,"ngan sach","bao nhieu tien","so du","con lai","da ky bao nhieu","con bao nhieu","chi phi","muc phi","budget","balance","remaining","how much","cam ket","committed");
    if (q.matches("[0-9.,]+") || has(q,"trieu","million","tr ","vnd","₫","ty dong") || q.matches(".*[0-9].*") && (money || has(q,"phi","fee","if ","neu "))) return "BUDGET_SIMULATION";
    if (has(q,"du ngan sach","chap nhan","du tien","chot duoc","co the chot","afford","can i ","enough","can we ","vuot ngan sach","gui loi moi nay","du de moi","du de chot","du de gui")) return "DEAL_AFFORDABILITY";
    if (money || has(q,"cho ky bao nhieu","bao nhieu dang cho ky","toi da de gui","available to invite")) return "BUDGET_INQUIRY";
    if (has(q,"hop dong","contract","ban giao","ai ky","ai can ky","sign","handover","delivery")) return "CONTRACT_STATUS";
    return "GENERAL_INQUIRY";
  }

  private static final Pattern AMOUNT=Pattern.compile(
      "(?<![a-z0-9.,])([0-9]+(?:[.,][0-9]+)*)\\s*(trieu|million|vnd|₫)?(?![a-z0-9])");
  static BigDecimal amount(String text) {
    String q=fold(text);
    if (q.matches(".*(?:[-−]\\s*\\d|\\d\\s*(?:ty|ti|nghin|ngan\\b|billion|thousand|usd|k\\b)).*")
        || q.contains("tang them") || q.contains("giam di") || q.contains("increase by")) return null;
    var m=AMOUNT.matcher(q);
    if (!m.find()) return null;
    String raw=m.group(1), unit=m.group(2);
    if (m.find() || raw.length()>21 || q.matches(".*[0-9] (?:[0-9]|usd).*")) return null;
    boolean millions="trieu".equals(unit)||"million".equals(unit);
    BigDecimal result;
    if (millions && raw.matches("[0-9]+([.,][0-9]{1,2})?"))
      result=new BigDecimal(raw.replace(',','.')).movePointRight(6);
    else if (!millions && raw.matches("[0-9]+|[0-9]{1,3}(?:\\.[0-9]{3})+|[0-9]{1,3}(?:,[0-9]{3})+"))
      result=new BigDecimal(raw.replace(".","").replace(",",""));
    else return null;
    return result.signum()>0 && result.precision()<=15 && (unit!=null || raw.length()>=4) ? result : null;
  }
}