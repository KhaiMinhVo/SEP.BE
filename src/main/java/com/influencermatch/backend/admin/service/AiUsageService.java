package com.influencermatch.backend.admin.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@Slf4j
public class AiUsageService {
  private final JdbcTemplate jdbc;

  public void record(String model, String feature, JsonNode response) {
    JsonNode usage = response.path("usageMetadata");
    boolean available = usage.isObject() && usage.has("totalTokenCount");
    try {
      jdbc.update("INSERT INTO ai_usage (provider, model, feature, prompt_tokens, output_tokens, total_tokens, token_count_available) VALUES (?, ?, ?, ?, ?, ?, ?)",
          "gemini", model, feature,
          usage.path("promptTokenCount").asLong(0), usage.path("candidatesTokenCount").asLong(0),
          usage.path("totalTokenCount").asLong(0), available);
    } catch (Exception e) {
      log.warn("Could not save AI usage: {}", e.getClass().getSimpleName());
    }
  }

  public Map<String, Object> summary(LocalDate from, LocalDate to) {
    var start = from.atStartOfDay();
    var end = to.plusDays(1).atStartOfDay();
    Map<String, Object> totals = jdbc.queryForMap("SELECT COUNT(*) AS calls, COALESCE(SUM(prompt_tokens),0) AS prompt_tokens, COALESCE(SUM(output_tokens),0) AS output_tokens, COALESCE(SUM(total_tokens),0) AS total_tokens, COUNT(*) FILTER (WHERE NOT token_count_available) AS missing_usage FROM ai_usage WHERE created_at >= ? AND created_at < ?", start, end);
    List<Map<String, Object>> features = jdbc.queryForList("SELECT feature, model, COUNT(*) AS calls, COALESCE(SUM(prompt_tokens),0) AS prompt_tokens, COALESCE(SUM(output_tokens),0) AS output_tokens, COALESCE(SUM(total_tokens),0) AS total_tokens FROM ai_usage WHERE created_at >= ? AND created_at < ? GROUP BY feature, model ORDER BY calls DESC", start, end);
    return Map.of("from", from, "to", to, "billingMode", "FREE", "actualCostUsd", 0, "totals", totals, "features", features);
  }
}
