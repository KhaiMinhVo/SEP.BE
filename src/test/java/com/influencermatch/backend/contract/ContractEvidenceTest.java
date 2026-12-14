package com.influencermatch.backend.contract;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.influencermatch.backend.cooperation.CollaborationVideoStorage;
import com.influencermatch.backend.exception.ValidationException;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ContractEvidenceTest {
  @Test void otpIsBoundToEverySignatureField() {
    var provider = new InternalOtpPdfProvider(Base64.getEncoder().encodeToString(new byte[32]));
    var id = UUID.randomUUID();
    var challenge = new ContractSigningProvider.Challenge(id, 1, "abc", "BRAND", "brand@example.test");
    String otp = provider.generateCode();
    assertTrue(otp.matches("[0-9]{6}"));
    byte[] digest = provider.digest(challenge, otp);
    assertTrue(provider.verify(challenge, otp, digest));
    for (var changed : List.of(
        new ContractSigningProvider.Challenge(UUID.randomUUID(), 1, "abc", "BRAND", "brand@example.test"),
        new ContractSigningProvider.Challenge(id, 2, "abc", "BRAND", "brand@example.test"),
        new ContractSigningProvider.Challenge(id, 1, "def", "BRAND", "brand@example.test"),
        new ContractSigningProvider.Challenge(id, 1, "abc", "CREATOR", "brand@example.test"),
        new ContractSigningProvider.Challenge(id, 1, "abc", "BRAND", "other@example.test"))) {
      assertFalse(provider.verify(changed, otp, digest));
    }
    assertFalse(provider.verify(challenge, "", digest));
  }

  @Test void privateArtifactRoundTripChecksStoredBytes() throws Exception {
    var storage = mock(CollaborationVideoStorage.class);
    var files = new ContractStorageService(storage);
    byte[] pdf = files.render("Biên bản nghiệm thu", List.of("Đã hoàn tất hợp tác."));
    var id = UUID.randomUUID();
    when(storage.storeContractPdf(pdf)).thenReturn(id);
    var file = files.store(pdf);
    when(storage.readContractPdf(id)).thenReturn(pdf, new byte[]{1});
    assertArrayEquals(pdf, files.read(file));
    assertThrows(IllegalStateException.class, () -> files.read(file));
    assertThrows(ValidationException.class, () -> files.store(new byte[]{1}));
    assertThrows(ValidationException.class, () -> files.store(new byte[15 * 1024 * 1024 + 1]));
  }
}
