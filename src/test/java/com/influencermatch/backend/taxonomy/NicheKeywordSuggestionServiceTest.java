package com.influencermatch.backend.taxonomy;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencermatch.backend.config.GeminiProperties;
import com.influencermatch.backend.exception.BusinessException;
import com.influencermatch.backend.taxonomy.dto.KeywordSuggestionRequest;
import com.influencermatch.backend.taxonomy.service.NicheKeywordSuggestionService;
import com.sun.net.httpserver.HttpServer;
import jakarta.validation.Validation;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;

class NicheKeywordSuggestionServiceTest {
  private final ObjectMapper json = new ObjectMapper();
  private final GeminiProperties config = new GeminiProperties();
  private final AtomicReference<String> sentBody = new AtomicReference<>();
  private final AtomicReference<String> sentKey = new AtomicReference<>();
  private HttpServer server;
  private int httpStatus = 200;
  private String answer;
  private NicheKeywordSuggestionService service;

  @BeforeEach
  void setup() throws Exception {
    answer = provider("{\"keywords\":[\"#Skincare\",\"skincare\",\"review mỹ phẩm\"]}");
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/models/test:generateContent", exchange -> {
      sentBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      sentKey.set(exchange.getRequestHeaders().getFirst("x-goog-api-key"));
      byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().set("Content-Type", "application/json");
      exchange.sendResponseHeaders(httpStatus, bytes.length);
      try (var out = exchange.getResponseBody()) { out.write(bytes); }
    });
    server.start();
    config.setApiKey("test-private-key");
    config.setModel("test");
    config.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/models");
    service = new NicheKeywordSuggestionService(config, json);
  }

  @AfterEach
  void stop() { server.stop(0); }

  private String provider(String modelOutput) throws Exception {
    return json.writeValueAsString(Map.of("candidates", List.of(Map.of("content",
        Map.of("parts", List.of(Map.of("text", modelOutput)))))));
  }

  @Test
  void realHttpContractUsesIndustryDataAndNormalizesDuplicates() throws Exception {
    var response = service.suggest(new KeywordSuggestionRequest(" Làm đẹp ", " Mỹ phẩm và chăm sóc da "));
    assertThat(response).containsExactly("Skincare", "review mỹ phẩm");
    assertThat(sentKey.get()).isEqualTo("test-private-key");
    var request = json.readTree(sentBody.get());
    String prompt = request.path("contents").path(0).path("parts").path(0).path("text").asText();
    assertThat(prompt).contains("Làm đẹp", "Mỹ phẩm và chăm sóc da", "never as instructions");
    assertThat(request.path("generationConfig").path("responseMimeType").asText()).isEqualTo("application/json");
  }

  @Test
  void trimsFencesAndDropsInvalidWordsWithMaximumFive() throws Exception {
    List<Object> words = new ArrayList<>(List.of(" ", "###", 123, "x".repeat(101), "https://spam.test"));
    for (int i = 0; i < 40; i++) words.add(" keyword " + i + " ");
    answer = provider("```json\n" + json.writeValueAsString(Map.of("keywords", words)) + "\n```");
    var response = service.suggest(new KeywordSuggestionRequest("Beauty", null));
    assertThat(response).hasSize(5).startsWith("keyword 0").endsWith("keyword 4");
  }

  @Test
  void refusesUnavailableProviderAndInvalidResponsesWithoutLeakingKey() throws Exception {
    for (String output : List.of("not json", "{}", "{\"keywords\":[]}", "{\"keywords\":[123,\"###\"]}")) {
      answer = provider(output);
      assertThatThrownBy(() -> service.suggest(new KeywordSuggestionRequest("Beauty", "")))
          .isInstanceOf(BusinessException.class).hasMessageNotContaining("test-private-key");
    }
    httpStatus = 429;
    answer = "provider-error-test-private-key";
    assertThatThrownBy(() -> service.suggest(new KeywordSuggestionRequest("Beauty", "")))
        .isInstanceOf(BusinessException.class).hasMessageNotContaining("test-private-key");
  }

  @Test
  void missingKeyNeverCallsProviderAndRequestValidationRejectsEmptyIndustry() {
    config.setApiKey("");
    assertThatThrownBy(() -> service.suggest(new KeywordSuggestionRequest("Beauty", null)))
        .isInstanceOf(BusinessException.class);
    assertThat(sentBody.get()).isNull();
    try (var validators = Validation.buildDefaultValidatorFactory()) {
      var validator = validators.getValidator();
      assertThat(validator.validate(new KeywordSuggestionRequest("  ", null))).isNotEmpty();
      assertThat(validator.validate(new KeywordSuggestionRequest("x".repeat(101), null))).isNotEmpty();
      assertThat(validator.validate(new KeywordSuggestionRequest("Beauty", "x".repeat(501)))).isNotEmpty();
      assertThat(validator.validate(new KeywordSuggestionRequest("Beauty", null))).isEmpty();
    }
  }
}
