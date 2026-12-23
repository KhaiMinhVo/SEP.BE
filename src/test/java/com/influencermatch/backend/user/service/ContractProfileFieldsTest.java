package com.influencermatch.backend.user.service;

import static org.junit.jupiter.api.Assertions.*;

import com.influencermatch.backend.exception.ValidationException;
import com.influencermatch.backend.user.enums.Role;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ContractProfileFieldsTest {

  private static Map<String, String> validBrand(String taxCode) {
    return Map.of(
        "client_name", "Cong ty TNHH Demo",
        "client_address", "123 Nguyen Hue, Q1, TP.HCM",
        "client_tax_code", taxCode,
        "client_rep", "Nguyen Van A",
        "client_rep_title", "Giam doc",
        "sign_place", "TP. Ho Chi Minh");
  }

  private static Map<String, String> validCreator(String idNo, String taxCode, String bankAccount) {
    return Map.of(
        "contractor_name", "Tran Thi B",
        "contractor_birth_date", "2000-05-15",
        "contractor_id_no", idNo,
        "contractor_id_issue", "Cuc CSQLHC ve TTXH cap 10/05/2021",
        "contractor_address", "45 Le Loi, Q1, TP.HCM",
        "contractor_bank_account", bankAccount,
        "contractor_tax_code", taxCode);
  }

  @Test
  void acceptsBrandTenAndThirteenDigitTaxCodes() {
    assertEquals("0312345678", ContractProfileFields.validate(Role.BRAND, validBrand("0312345678")).get("client_tax_code"));
    assertEquals("0312345678-001", ContractProfileFields.validate(Role.BRAND, validBrand("0312345678-001")).get("client_tax_code"));
    assertThrows(ValidationException.class, () -> ContractProfileFields.validate(Role.BRAND, validBrand("ABC123")));
  }

  @Test
  void acceptsCreatorTenDigitMstAndTwelveDigitPersonalIdPerCircular86() {
    var legacy = ContractProfileFields.validate(Role.CREATOR, validCreator("079200012345", "8123456789", "Vietcombank - 0071001234567 - TRAN THI B"));
    assertEquals("8123456789", legacy.get("contractor_tax_code"));

    var personalId = ContractProfileFields.validate(Role.CREATOR, validCreator("079200012345", "079200012345", "Vietcombank - 0071001234567 - TRAN THI B"));
    assertEquals("079200012345", personalId.get("contractor_tax_code"));

    assertThrows(ValidationException.class,
        () -> ContractProfileFields.validate(Role.CREATOR, validCreator("079200012345", "12345", "Vietcombank - 0071001234567 - TRAN THI B")));
  }

  @Test
  void enforcesStructuredCreatorBankAccountAndRejectsNineDigitLegacyCmnd() {
    assertThrows(ValidationException.class,
        () -> ContractProfileFields.validate(Role.CREATOR, validCreator("123456789", "079200012345", "Vietcombank - 0071001234567 - TRAN THI B")));
    assertThrows(ValidationException.class,
        () -> ContractProfileFields.validate(Role.CREATOR, validCreator("12345", "079200012345", "Vietcombank - 0071001234567 - TRAN THI B")));
    assertThrows(ValidationException.class,
        () -> ContractProfileFields.validate(Role.CREATOR, validCreator("079200012345", "079200012345", "0071001234567")));
    assertThrows(ValidationException.class,
        () -> ContractProfileFields.validate(Role.CREATOR, validCreator("079200012345", "079200012345", "Vietcombank - TRAN THI B")));
  }
}
