package com.influencermatch.backend.cooperation;

import com.fasterxml.jackson.databind.JsonNode;
import com.influencermatch.backend.exception.BusinessException;
import com.influencermatch.backend.exception.ErrorCode;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
class EContractClient {
  private final RestClient http;
  private final boolean enabled;
  private final String template;

  EContractClient(@Value("${ECONTRACT_ENABLED:false}") boolean enabled,
      @Value("${ECONTRACT_API_KEY:}") String key, @Value("${ECONTRACT_WEBHOOK_SECRET:}") String webhookSecret,
      @Value("${ECONTRACT_TEMPLATE_ID:}") String template) {
    this.enabled = enabled && !key.isBlank() && !webhookSecret.isBlank() && !template.isBlank();
    this.template = template;
    var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5)).build());
    factory.setReadTimeout(Duration.ofSeconds(12));
    this.http = RestClient.builder().baseUrl("https://api.econtract.online/api/v1")
        .requestFactory(factory).defaultHeaders(headers -> headers.setBearerAuth(key)).build();
  }

  boolean enabled() { return enabled; }
  String template() { return template; }

  JsonNode get(String path, Object... args) {
    return request(() -> http.get().uri(path, args).retrieve().body(JsonNode.class));
  }

  JsonNode post(String path, Object body, String key, Object... args) {
    return request(() -> {
      try {
        return send(path, body, key, args);
      } catch (org.springframework.web.client.HttpClientErrorException rejected) {
        if (!"/contracts/send".equals(path) || !(body instanceof com.fasterxml.jackson.databind.node.ObjectNode draft)
            || !draft.hasNonNull("redirectUrl") || !redirectRejected(rejected.getStatusCode().value(),
                rejected.getResponseBodyAsString())) throw rejected;
        org.slf4j.LoggerFactory.getLogger(EContractClient.class)
            .warn("Provider rejected redirect URL. Retrying draft without automatic return.");
        var fallback = draft.deepCopy();
        fallback.remove("redirectUrl");
        return send(path, fallback, key + "-no-redirect", args);
      }
    });
  }

  static boolean redirectRejected(int status, String detail) {
    if (status != 400 && status != 422) return false;
    String message = detail.toLowerCase(java.util.Locale.ROOT);
    return message.contains("redirect") && (message.contains("allow") || message.contains("invalid")
        || message.contains("domain") || message.contains("whitelist") || message.contains("not registered")
        || message.contains("not permitted") || message.contains("should not exist"));
  }

  private JsonNode send(String path, Object body, String key, Object... args) {
    return http.post().uri(path, args).header("Idempotency-Key", key)
        .body(body).retrieve().body(JsonNode.class);
  }

  byte[] pdf(String providerId, boolean signed) {
    return request(() -> http.get().uri(signed ? "/contracts/{id}/document?version=signed"
        : "/contracts/{id}/document", providerId).retrieve().body(byte[].class));
  }

  private <T> T request(java.util.function.Supplier<T> operation) {
    try {
      return operation.get();
    } catch (RestClientException failure) {
      String reason = failure instanceof org.springframework.web.client.RestClientResponseException response
          ? response.getStatusCode().toString() : failure.getClass().getSimpleName();
      org.slf4j.LoggerFactory.getLogger(EContractClient.class).warn("eContract request failed: {}",reason);
      throw new BusinessException(ErrorCode.ECONTRACT_UNAVAILABLE, "Không thể hoàn tất yêu cầu với eContract. Vui lòng thử lại.");
    }
  }
}
