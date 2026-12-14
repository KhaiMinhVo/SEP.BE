package com.influencermatch.backend.brand;

import static org.assertj.core.api.Assertions.assertThat;

import com.influencermatch.backend.brand.dto.BrandRequest;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BrandRequestValidationTest {
  static final ValidatorFactory factory = Validation.buildDefaultValidatorFactory();

  @AfterAll static void close() { factory.close(); }

  BrandRequest request(String name) {
    return new BrandRequest(null, name, null, null, null, null, null, null, null, null, null, null);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "   "})
  void createBrandProfile_UTCID06_requiresBusinessName(String name) {
    assertThat(factory.getValidator().validate(request(name))).singleElement().satisfies(v -> {
      assertThat(v.getPropertyPath().toString()).isEqualTo("businessName");
      assertThat(v.getConstraintDescriptor().getAnnotation().annotationType())
          .isEqualTo(jakarta.validation.constraints.NotBlank.class);
    });
  }

  @Test void createBrandProfile_UTCID07_rejectsBusinessNameOverTwoHundredCharacters() {
    assertThat(factory.getValidator().validate(request("A".repeat(201)))).singleElement().satisfies(v -> {
      assertThat(v.getPropertyPath().toString()).isEqualTo("businessName");
      assertThat(v.getConstraintDescriptor().getAnnotation().annotationType())
          .isEqualTo(jakarta.validation.constraints.Size.class);
    });
  }

  @Test void createBrandProfile_acceptsExactlyTwoHundredCharacters() {
    assertThat(factory.getValidator().validate(request("A".repeat(200)))).isEmpty();
  }
}
