package com.influencermatch.backend.contract;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public final class InternalOtpPdfProvider implements ContractSigningProvider {
  private final SecureRandom random = new SecureRandom();
  private final String encodedSecret;

  public InternalOtpPdfProvider(@Value("${CONTRACT_OTP_HMAC_KEY:}") String encodedSecret) {
    this.encodedSecret = encodedSecret;
  }

  @Override
  public String generateCode() {
    return String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
  }

  @Override
  public byte[] digest(Challenge challenge, String code) {
    byte[] secret = Base64.getDecoder().decode(encodedSecret);
    if (secret.length < 32) throw new IllegalStateException("Contract OTP requires a 256-bit secret");
    String payload = String.join(":", challenge.contractId().toString(), Integer.toString(challenge.version()),
        challenge.draftSha256(), challenge.partyRole(), challenge.signerContact(), code);
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret, "HmacSHA256"));
      return mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Contract OTP is unavailable", e);
    }
  }

  @Override
  public boolean verify(Challenge challenge, String code, byte[] storedDigest) {
    return code != null && code.matches("[0-9]{6}") && storedDigest != null
        && MessageDigest.isEqual(storedDigest, digest(challenge, code));
  }
}
