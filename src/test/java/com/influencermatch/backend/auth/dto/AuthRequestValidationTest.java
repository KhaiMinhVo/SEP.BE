package com.influencermatch.backend.auth.dto;

import static org.assertj.core.api.Assertions.*;

import com.influencermatch.backend.support.TestAuthHttp;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class AuthRequestValidationTest {
  static final ValidatorFactory factory = Validation.buildDefaultValidatorFactory();
  @AfterAll static void close() { factory.close(); }

  RegisterRequest registration() {
    return RegisterRequest.builder().email("brand@example.test").password("Abc12345")
        .fullName("Test Brand").phoneNumber("0912345678")
        .policyAcceptance(TestAuthHttp.acceptance()).contractProfile(TestAuthHttp.brandContractProfile()).build();
  }

  static Stream<Arguments> missingRegistrationFields() {
    return Stream.of(
        Arguments.of("UTCID04", "password", (Consumer<RegisterRequest>) r -> r.setPassword("Abc1234"), "Password must be at least 8 characters."),
        Arguments.of("UTCID05", "password", (Consumer<RegisterRequest>) r -> r.setPassword(null), "Password is required."),
        Arguments.of("UTCID06", "email", (Consumer<RegisterRequest>) r -> r.setEmail(null), "Email is required."),
        Arguments.of("UTCID07", "fullName", (Consumer<RegisterRequest>) r -> r.setFullName(null), "Full name is required."),
        Arguments.of("UTCID08", "phoneNumber", (Consumer<RegisterRequest>) r -> r.setPhoneNumber(null), null),
        Arguments.of("UTCID09", "policyAcceptance", (Consumer<RegisterRequest>) r -> r.setPolicyAcceptance(null), null));
  }

  @ParameterizedTest(name = "register {0}: invalid {1}")
  @MethodSource("missingRegistrationFields")
  void registrationRejectsInvalidField(String caseId, String field, Consumer<RegisterRequest> change, String message) {
    var request = registration();
    change.accept(request);
    var violations = factory.getValidator().validate(request);
    assertThat(violations).as(caseId).singleElement().satisfies(v -> {
      assertThat(v.getPropertyPath().toString()).isEqualTo(field);
      if (message != null) assertThat(v.getMessage()).isEqualTo(message);
    });
  }

  @Test
  @DisplayName("register UTCID02 [B]: Eight-character password satisfies request validation")
  void minimumEightCharacterPasswordIsValid() {
    var request = registration();
    assertThat(request.getPassword()).hasSize(8);
    assertThat(factory.getValidator().validate(request)).isEmpty();
  }

  @Test
  @DisplayName("login UTCID07 [A]: Blank email is required")
  void loginRejectsBlankEmail() {
    var request = LoginRequest.builder().email("").password("Password123!").build();
    assertThat(factory.getValidator().validate(request)).singleElement().satisfies(v -> {
      assertThat(v.getPropertyPath().toString()).isEqualTo("email");
      assertThat(v.getMessage()).isEqualTo("Email is required.");
    });
  }

  @Test
  @DisplayName("login UTCID08 [A]: Password is required")
  void loginRejectsMissingPassword() {
    var request = LoginRequest.builder().email("brand@example.test").password(null).build();
    assertThat(factory.getValidator().validate(request)).singleElement().satisfies(v -> {
      assertThat(v.getPropertyPath().toString()).isEqualTo("password");
      assertThat(v.getMessage()).isEqualTo("Password is required.");
    });
  }

  @ParameterizedTest(name = "refreshToken {0}: required token")
  @org.junit.jupiter.params.provider.CsvSource(value = {"UTCID06|NULL", "UTCID07|'   '"}, delimiter = '|', nullValues = "NULL")
  void refreshRejectsMissingOrBlankToken(String caseId, String token) {
    assertThat(factory.getValidator().validate(new RefreshTokenRequest(token))).as(caseId)
        .singleElement().satisfies(v -> assertThat(v.getPropertyPath().toString()).isEqualTo("refreshToken"));
  }
}
