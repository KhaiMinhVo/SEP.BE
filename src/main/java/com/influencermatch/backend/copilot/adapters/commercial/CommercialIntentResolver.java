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
  static boolean has(String q, String... words) {
    for (var word : words) if (q.contains(word)) return true;
    return false;
  }
  static boolean inviting(String q) {
    return has(fold(q),"gui loi moi","moi voi","de moi","gui de xuat","send an invitation","invite","send offer");
  }
  static boolean expanded(String text) {
    return has(fold(text),"tong hop","tong quan","liet ke","danh sach","chi tiet","xem bang","so sanh",
        "overview","breakdown","summary","list ","details","compare","show table");
  }

  static String focus(String text) {
    String q=fold(text);
    if (has(q,"kpi","luot xem","views")) return "kpi";
    if (has(q,"thoi han","han giao","han ban giao","deadline","due date")) return "due";
    if (has(q,"dieu khoan","terms")) return "terms";
    if (has(q,"an pham","deliverable")) return "items";
    if (has(q,"phi","thu lao","gia tang","gia giam","muc gia","gia da","fee","price","de xuat bao nhieu","how much did","how much is the offer","gia bao nhieu")) return "fee";
    return "";
  }

  static String resolve(String text) {
    String q=fold(text);
    if (has(q,"otp","ky roi","chua ky duoc","verification code","already signed")) return "CONTRACT_STATUS";
    if (has(q,"bang gia","rate card","ratecard","price list")) return "RATE_CARD";
    if (has(q,"ban dau","dau tien","original proposal","first offer","first proposal","nhuong bo","concessions")) return "BASELINE";
    if (has(q,"chua the bat dau","chua bat dau","bi chan","can tro","blocking this deal","can't start","cannot start","why can't we","not started")) return "READINESS";
    if (has(q,"hom nay","uu tien","bo sot","cho toi phan hoi","hop dong nao","chien dich chua the",
        "rui ro nao trong","chien dich dang co rui ro","today","priorit","overlook","waiting for my response",
        "which contracts","campaign risks","risks in this campaign","blocking this campaign")) return "PRIORITIES";
    if (has(q,"co nen","co loi hon","co loi khong","co loi gi","hop ly","dang can nhac","can chu y","tra them","hieu qua chi phi",
        "moi kpi","rui ro gi neu","nen tra","chon muc phi","nen dua ra","danh gia de xuat","phan tich de xuat",
        "nen chot","nen chap nhan","nen dong y","should we accept","should i accept","worth","reasonable","better","trade-off","cost per","risks if","what fee","suggest a fee",
        "pay more","what should i pay","review the terms","most important changes")) return "ANALYSIS";
    if (has(q,"ben nao","which side","who changed more")) return "NEGOTIATION_HISTORY";
    if (has(q,"@","nhom da chon","nhung creator nao","cac creator","tat ca","nhieu creator","which creators",
        "selected deals","selected creators","all creators","all deals","sign with","confirm all","creator nay thi anh huong","ky hop dong voi","ky voi nhom","nhom nay","anh huong den ai neu ky voi")
        || q.matches(".*(?:chot|ky voi|confirm|choose|chon) +[^,]+(?:,| va | and ).+") && !has(q,"khac nhau","difference","trieu","million")) return "GROUP";
    if (has(q,"ly do het han","tai sao het han","why did","why has") && has(q,"het han","expire")) return "NEXT_ACTION";
    if (has(q,"het han","expiry","expire","expiring")) return "EXPIRY_RISK";
    if (has(q,"ai ky","ai chua ky","ai da ky","ai can ky","ai se ky","who","waiting for whom")
        && has(q,"ky","sign")) return "CONTRACT_STATUS";
    if (has(q,"da dong y","dong y chua","da chap nhan","has the creator accepted","trang thai loi moi","invitation status")) return "DEAL_STATUS";
    if (has(q,"thanh toan","paid","actual spend","chi thuc te")) return "BUDGET_INQUIRY";
    if (has(q,"ngan sach","budget") && has(q,"khac","difference","differ","tai sao","why","explain","giai thich")
        && has(q,"moi","chot","invite","confirm","cam ket","commit","invitation")) return "BUDGET_EXPLANATION";
    if (has(q,"bao nhieu luot xem","how many views")) return "PROPOSAL_CURRENT";
    if (has(q,"lich su","history","bao nhieu lan","bao nhieu luot","how many rounds","ai vua phan hoi","last responded","negotiation rounds")) return "NEGOTIATION_HISTORY";
    if (has(q,"tiep theo","lam gi","next step","what should","what next")) return "NEXT_ACTION";
    boolean money=has(q,"ngan sach","bao nhieu tien","so du","con lai","da ky bao nhieu","con bao nhieu",
        "chi phi","muc phi","budget","balance","remaining","how much","cam ket","committed",
        "tien cho ky","tien dang cho ky","cho ky bao nhieu","bao nhieu dang cho ky","phi cho ky",
        "phi dang cho ky","tien da ky","dang cho ky bao nhieu","amount pending","fees pending",
        "bao nhieu cho ky","da ghi nhan","tong phi dang thuong luong","pending contract signature",
        "pending signature","awaiting signature","to be signed","available to invite","toi da de gui",
        "toi da bao nhieu","moi toi da","maximum invitation","maximum fee","maximum amount");
    if (q.matches("[0-9.,]+") || q.matches(".*[0-9].*") && (money || has(q,"trieu","million","vnd","₫","phi","fee","if ","neu "))) return "BUDGET_SIMULATION";
    if (has(q,"du ngan sach","chap nhan","du tien","chot duoc","co the chot","afford","enough","vuot ngan sach","gui loi moi nay","du de moi","du de chot","du de gui","neu dong y","if i accept","if we accept","if i confirm")) return "DEAL_AFFORDABILITY";
    if (has(q,"so sanh","compare") && has(q,"ngan sach","budget")) return "BUDGET_INQUIRY";
    if (has(q,"thay doi","dieu chinh gi","so sanh","khac gi","changed","change","compare","difference","diff between","tang bao nhieu","giam bao nhieu","so voi truoc","increase","decrease","tang phi","giam phi","gia tang","gia giam")) return "PROPOSAL_DIFF";
    if (has(q,"phi de xuat","proposed fee","creator asking","creator propose","de xuat bao nhieu")
        && !has(q,"ngan sach","budget","cho ky","cam ket")) return "PROPOSAL_CURRENT";
    if (money && has(q,"cho ky","da ky","ngan sach","budget","cam ket","committed","toi da","maximum","invite","signature","pending","signed","thuong luong","negotiating")) return "BUDGET_INQUIRY";
    if (has(q,"thuong luong","dam phan","negotiation")) return "NEGOTIATION_HISTORY";
    if (has(q,"thoi han ban giao","han ban giao","delivery deadline","due date")) return "PROPOSAL_CURRENT";
    if (has(q,"hop dong","contract","ban giao","sign","handover","delivery")) return "CONTRACT_STATUS";
    if (!focus(q).isEmpty() || has(q,"de xuat hien tai","current proposal","creator asking")) return "PROPOSAL_CURRENT";
    if (q.matches("(how much|bao nhieu tien)[?!. ]*")) return "GENERAL_INQUIRY";
    return money ? "BUDGET_INQUIRY" : "GENERAL_INQUIRY";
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