package com.influencermatch.backend.cooperation;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;

class EContractRedirectTest {
  @Test void fallbackOnlyOnExplicitValidationFailure() {
    assertThat(EContractClient.redirectRejected(400, "Redirect URL host not allowed")).isTrue();
    assertThat(EContractClient.redirectRejected(422, "INVALID_REDIRECT_URL")).isTrue();
    assertThat(EContractClient.redirectRejected(400, "Invalid template")).isFalse();
    for (int status : new int[]{401,403,409,429,500,503})
      assertThat(EContractClient.redirectRejected(status, "INVALID_REDIRECT_URL")).isFalse();
  }
}
