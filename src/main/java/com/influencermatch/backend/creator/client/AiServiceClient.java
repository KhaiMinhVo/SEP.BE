package com.influencermatch.backend.creator.client;

import com.influencermatch.backend.recommendation.dto.ExplainRequestDto;
import com.influencermatch.backend.recommendation.dto.ExplainResponseDto;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Slf4j
@Component
public class AiServiceClient {

  private final RestClient restClient;
  private final RestClient searchRestClient;
  // Cache only validated search vectors, never brand evidence or failed responses.
  // Bound both memory and lifetime so provider changes cannot leave stale vectors indefinitely.
  private final Map<String, CachedEmbedding> embeddingCache = new LinkedHashMap<>(16, 0.75f, true);
  private static final int MAX_CACHED_EMBEDDINGS = 256;
  private static final long EMBEDDING_TTL_NANOS = Duration.ofMinutes(5).toNanos();

  private record CachedEmbedding(List<Float> vector, long createdAt) {}

  private synchronized List<Float> cachedEmbedding(String text) {
    var cached = embeddingCache.get(text);
    if (cached == null) return null;
    if (System.nanoTime() - cached.createdAt() >= EMBEDDING_TTL_NANOS) {
      embeddingCache.remove(text);
      return null;
    }
    return cached.vector();
  }

  private synchronized void cacheEmbedding(String text, List<Float> vector) {
    if (vector.size() != 768 || vector.stream().anyMatch(v -> !Float.isFinite(v))
        || vector.stream().noneMatch(v -> v != 0.0f)) return;
    embeddingCache.put(text, new CachedEmbedding(vector, System.nanoTime()));
    while (embeddingCache.size() > MAX_CACHED_EMBEDDINGS) {
      embeddingCache.remove(embeddingCache.keySet().iterator().next());
    }
  }

  public AiServiceClient(String aiServiceUrl) {
    this(aiServiceUrl, Duration.ofSeconds(1), Duration.ofSeconds(3));
  }

  @org.springframework.beans.factory.annotation.Autowired
  public AiServiceClient(
      @Value("${ai.service.url:http://localhost:8000/api/v1/ai/embed}") String aiServiceUrl,
      @Value("${ai.service.search-connect-timeout:1s}") Duration searchConnectTimeout,
      @Value("${ai.service.search-read-timeout:3s}") Duration searchReadTimeout) {
    SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
    requestFactory.setConnectTimeout(Duration.ofSeconds(5));
    requestFactory.setReadTimeout(Duration.ofSeconds(15));

    String base = aiServiceUrl != null ? aiServiceUrl.trim() : "http://localhost:8000/api/v1/ai";
    if (base.endsWith("/embed")) {
      base = base.substring(0, base.length() - "/embed".length());
    } else if (base.endsWith("/")) {
      base = base.substring(0, base.length() - 1);
    }

    this.restClient = RestClient.builder().baseUrl(base).requestFactory(requestFactory).build();
    var searchFactory = new SimpleClientHttpRequestFactory();
    searchFactory.setConnectTimeout(searchConnectTimeout);
    searchFactory.setReadTimeout(searchReadTimeout);
    this.searchRestClient = RestClient.builder().baseUrl(base).requestFactory(searchFactory).build();
    log.info("Initialized AiServiceClient with base endpoint: {}", base);
  }

  /** Strict M4 embedding contract; failures propagate to durable retries. */
  public List<Float> getBrandEmbedding(String text, String expectedModel) {
    if (text == null || text.isBlank())
      throw new IllegalArgumentException("No semantic Brand context");
    var response =
        restClient
            .post()
            .uri("/embed")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("text", text))
            .retrieve()
            .body(com.fasterxml.jackson.databind.JsonNode.class);
    if (response == null
        || !"success".equals(response.path("status").asText())
        || !expectedModel.equals(response.path("model").asText())
        || response.path("dimensions").asInt() != 768
        || !response.path("vector").isArray()
        || response.path("vector").size() != 768)
      throw new IllegalStateException("Invalid embedding response contract");
    var values = new java.util.ArrayList<Float>();
    boolean nonzero = false;
    for (var value : response.path("vector")) {
      if (!value.isNumber()
          || !Double.isFinite(value.asDouble())
          || !Float.isFinite(value.floatValue()))
        throw new IllegalStateException("Invalid embedding component");
      float f = value.floatValue();
      values.add(f);
      nonzero |= f != 0;
    }
    if (!nonzero) throw new IllegalStateException("Zero embedding is invalid");
    return List.copyOf(values);
  }

  @SuppressWarnings("unchecked")
  public List<Float> getEmbedding(String text) {
    if (text == null || text.isBlank()) return Collections.emptyList();
    var cached = cachedEmbedding(text);
    if (cached != null) return cached;
    try {
      Map<String, Object> response =
          searchRestClient
              .post()
              .uri("/embed")
              .contentType(MediaType.APPLICATION_JSON)
              .body(Map.of("text", text))
              .retrieve()
              .body(Map.class);

      if (response != null && response.containsKey("vector")) {
        List<?> rawVector = (List<?>) response.get("vector");
        var vector = rawVector.stream().map(val -> ((Number) val).floatValue()).toList();
        cacheEmbedding(text, vector);
        return vector;
      }
    } catch (Exception e) {
      log.error("Failed to fetch embedding from Python AI Service: {}", e.getMessage());
    }
    return Collections.emptyList();
  }

  /** XAI Engine Integration (POST /api/v1/ai/explain) kèm Fallback Circuit Breaker. */
  public ExplainResponseDto getExplanation(ExplainRequestDto request) {
    try {
      ExplainResponseDto response =
          restClient
              .post()
              .uri("/explain")
              .contentType(MediaType.APPLICATION_JSON)
              .body(request)
              .retrieve()
              .body(ExplainResponseDto.class);

      if (response != null && response.getSummary() != null) {
        response.setExplanationAvailable(true);
        return response;
      }
    } catch (Exception e) {
      log.warn(
          "Python AI Service /explain unavailable or timed out: {}. Using fallback card.",
          e.getMessage());
    }

    // Circuit Breaker Fallback: Trả về thẻ mặc định với explanationAvailable = false, không tạo
    // bằng chứng giả
    return ExplainResponseDto.builder()
        .status("fallback")
        .summary("Ứng viên được đề xuất dựa trên mô hình xếp hạng Four-Memory.")
        .reasons(
            List.of(
                "Quy mô người theo dõi và tỷ lệ tương tác phù hợp với mục tiêu đề ra",
                "Nội dung và danh mục hoạt động tương thích với tiêu chí của chiến dịch"))
        .explanationAvailable(false)
        .build();
  }
}
