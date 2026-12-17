package com.influencermatch.backend.user.service;

import com.influencermatch.backend.exception.ValidationException;
import com.influencermatch.backend.user.enums.Role;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

public final class ContractProfileFields {
  private static final Set<String> BRAND = Set.of("client_name", "client_address", "client_tax_code",
      "client_rep", "client_rep_title", "sign_place");
  private static final Set<String> CREATOR = Set.of("contractor_name", "contractor_birth_date", "contractor_id_no",
      "contractor_id_issue", "contractor_address", "contractor_bank_account", "contractor_tax_code");

  private ContractProfileFields() {}

  public static Map<String,String> validate(Role role, Map<String,String> fields) {
    Set<String> required = role == Role.BRAND ? BRAND : role == Role.CREATOR ? CREATOR : Set.of();
    if (required.isEmpty() || fields == null || !required.equals(fields.keySet())
        || fields.values().stream().anyMatch(value -> value == null || value.isBlank() || value.length() > 500)) {
      throw new ValidationException("Vui lòng điền đầy đủ thông tin hợp đồng của bạn.");
    }
    var clean = new LinkedHashMap<String,String>();
    fields.forEach((key,value) -> clean.put(key,value.trim()));
    if (role == Role.BRAND) {
      if (!clean.get("client_tax_code").matches("^\\d{10}(-\\d{3})?$")) {
        throw new ValidationException("Mã số thuế doanh nghiệp phải gồm 10 chữ số (hoặc 10-3 chữ số).");
      }
    }
    if (role == Role.CREATOR) {
      try {
        if (!LocalDate.parse(clean.get("contractor_birth_date")).isBefore(LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"))))
          throw new ValidationException("Ngày sinh không hợp lệ.");
      } catch (DateTimeParseException invalid) {
        throw new ValidationException("Ngày sinh không hợp lệ.");
      }
      if (!clean.get("contractor_id_no").matches("^\\d{12}$")) {
        throw new ValidationException("Số CCCD / Thẻ căn cước phải gồm đúng 12 chữ số (CMND 9 số không còn hiệu lực cho hợp đồng mới).");
      }
      if (!clean.get("contractor_tax_code").matches("^(\\d{10}|\\d{12})$")) {
        throw new ValidationException("Mã số thuế cá nhân hoặc số định danh cá nhân (Thông tư 86/2024/TT-BTC) phải gồm 10 hoặc 12 chữ số.");
      }
      String bank = clean.get("contractor_bank_account");
      boolean hasDigits = bank.matches(".*\\d{6,}.*");
      boolean hasLetters = bank.matches(".*\\p{L}{2,}.*");
      String[] parts = bank.split("\\s*[-,/|]\\s*");
      if (!hasDigits || !hasLetters || (parts.length < 3 && bank.trim().split("\\s+").length < 4)) {
        throw new ValidationException("Vui lòng nhập đủ thông tin tài khoản: Tên ngân hàng - Số tài khoản - Tên chủ tài khoản.");
      }
    }
    return clean;
  }
}
