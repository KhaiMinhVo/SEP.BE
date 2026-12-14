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
    if (role == Role.CREATOR) {
      try {
        if (!LocalDate.parse(clean.get("contractor_birth_date")).isBefore(LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"))))
          throw new ValidationException("Ngày sinh không hợp lệ.");
      } catch (DateTimeParseException invalid) {
        throw new ValidationException("Ngày sinh không hợp lệ.");
      }
    }
    return clean;
  }
}
