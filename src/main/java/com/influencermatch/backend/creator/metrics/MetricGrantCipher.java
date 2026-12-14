package com.influencermatch.backend.creator.metrics;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class MetricGrantCipher {
  private final ObjectMapper json;
  private final byte[] key;
  private final SecureRandom random = new SecureRandom();

  MetricGrantCipher(ObjectMapper json, @Value("${application.channel-metrics.encryption-key:}") String encoded) {
    this.json = json;
    this.key = encoded.isBlank() ? null : Base64.getDecoder().decode(encoded);
    if (key != null && key.length != 32) throw new IllegalArgumentException("Channel metrics key must be 32 bytes");
  }

  boolean configured() { return key != null; }

  String encrypt(UUID channel, UUID grant, MetricGrant value) {
    try {
      byte[] nonce = new byte[12];
      random.nextBytes(nonce);
      byte[] data = cipher(Cipher.ENCRYPT_MODE, channel, grant, nonce).doFinal(json.writeValueAsBytes(value));
      return Base64.getEncoder().encodeToString(ByteBuffer.allocate(12 + data.length).put(nonce).put(data).array());
    } catch (Exception error) {
      throw new IllegalStateException("Unable to encrypt channel metric grant");
    }
  }

  MetricGrant decrypt(UUID channel, UUID grant, String value) {
    try {
      byte[] data = Base64.getDecoder().decode(value);
      byte[] plain = cipher(Cipher.DECRYPT_MODE, channel, grant, Arrays.copyOf(data, 12))
          .doFinal(data, 12, data.length - 12);
      return json.readValue(plain, MetricGrant.class);
    } catch (Exception error) {
      throw new IllegalStateException("Unable to decrypt channel metric grant");
    }
  }

  private Cipher cipher(int operation, UUID channel, UUID grant, byte[] nonce) throws Exception {
    var cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(operation, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
    cipher.updateAAD((channel + ":" + grant).getBytes(StandardCharsets.US_ASCII));
    return cipher;
  }
}
