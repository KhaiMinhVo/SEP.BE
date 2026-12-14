package com.influencermatch.backend.cooperation;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class OutcomeFinanceTest {
  final ObjectMapper json = new ObjectMapper();

  JsonNode input() {
    return json.valueToTree(
        Map.of(
            "costs",
            List.of(Map.of("description", "Production", "amount", 1000)),
            "currency",
            "VND",
            "gmv",
            5000,
            "revenue",
            3000,
            "periodStart",
            "2026-11-01T00:00:00Z",
            "periodEnd",
            "2026-11-02T00:00:00Z",
            "posts",
            List.of(
                Map.of(
                    "periodStart",
                    "2026-11-01T00:00:00Z",
                    "periodEnd",
                    "2026-11-02T00:00:00Z",
                    "views",
                    2000,
                    "likes",
                    80,
                    "comments",
                    10,
                    "shares",
                    10))));
  }

  @Test
  void separatesRoiRoasAndExplicitActualCost() {
    var r = OutcomeFinance.calculate(json, input());
    assertThat(r.path("roas").decimalValue()).isEqualByComparingTo("5");
    assertThat(r.path("roi").decimalValue()).isEqualByComparingTo("2");
    assertThat(r.path("cpm").decimalValue()).isEqualByComparingTo("500");
    assertThat(r.path("cpe").decimalValue()).isEqualByComparingTo("10");
  }

  @Test
  void calculateOutcomeFinance_UTCID07_missingCostAmountIsRejected() {
    var data = input();
    ((com.fasterxml.jackson.databind.node.ObjectNode) data.path("costs").get(0)).remove("amount");
    assertThatThrownBy(() -> OutcomeFinance.calculate(json, data))
        .isInstanceOf(com.influencermatch.backend.exception.ValidationException.class)
        .hasMessageContaining("Cost amount required");
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(ints = {0, 1001})
  void calculateOutcomeFinance_UTCID08_09_rejectsPostCountOutsideLimits(int count) {
    var data = input();
    var sample = data.path("posts").get(0).deepCopy();
    var posts = ((com.fasterxml.jackson.databind.node.ObjectNode) data).putArray("posts");
    for (int i = 0; i < count; i++) posts.add(sample.deepCopy());
    var before = data.deepCopy();
    assertThatThrownBy(() -> OutcomeFinance.calculate(json, data))
        .isInstanceOf(com.influencermatch.backend.exception.ValidationException.class)
        .hasMessageContaining("Publication measurements required");
    assertThat(data).isEqualTo(before);
  }

  @Test
  void calculateOutcomeFinance_acceptsExactlyOneThousandMeasurements() {
    var data = input();
    var sample = data.path("posts").get(0).deepCopy();
    var posts = ((com.fasterxml.jackson.databind.node.ObjectNode) data).putArray("posts");
    for (int i = 0; i < 1000; i++) posts.add(sample.deepCopy());
    assertThat(OutcomeFinance.calculate(json, data).path("views").longValue()).isEqualTo(2_000_000L);
  }

  @Test
  void absentMetricDoesNotBecomeZero() {
    var p = input();
    ((com.fasterxml.jackson.databind.node.ObjectNode) p.path("posts").get(0)).remove("shares");
    var r = OutcomeFinance.calculate(json, p);
    assertThat(r.path("cpe").isNull()).isTrue();
    assertThat(r.path("shares").isNull()).isTrue();
    assertThat(r.path("cpeUnavailableReason").asText()).isEqualTo("MISSING_INPUT");
  }

  @Test
  void inconsistentPeriodsAreUnavailable() {
    var p = input();
    ((com.fasterxml.jackson.databind.node.ObjectNode) p).put("periodEnd", "2026-11-03T00:00:00Z");
    assertThat(OutcomeFinance.calculate(json, p).path("roasUnavailableReason").asText())
        .isEqualTo("INCONSISTENT_MEASUREMENT_PERIOD");
  }

  @Test
  void zeroCostDoesNotClaimFreeSuccess() {
    var p = input();
    ((com.fasterxml.jackson.databind.node.ObjectNode) p.path("costs").get(0)).put("amount", 0);
    assertThat(OutcomeFinance.calculate(json, p).path("roas").isNull()).isTrue();
  }

  @Test
  void rejectsInvalidMoneyAndFractionalMetrics() {
    var p = input();
    ((com.fasterxml.jackson.databind.node.ObjectNode) p.path("posts").get(0)).put("views", 1.2);
    assertThatThrownBy(() -> OutcomeFinance.calculate(json, p))
        .isInstanceOf(com.influencermatch.backend.exception.ValidationException.class);
  }

  @Test
  void postTrackingDeduplicatesButContentQueryIsRetained() {
    assertThat(
            CollaborationExecution.postKey(
                "TIKTOK", "https://www.tiktok.com/@name/video/123/?utm_source=test", null))
        .isEqualTo(
            CollaborationExecution.postKey(
                "TIKTOK", "https://www.tiktok.com/@name/video/123", null));
    assertThat(CollaborationExecution.postKey("FACEBOOK", "https://facebook.com/watch?v=12", null))
        .isNotEqualTo(
            CollaborationExecution.postKey("FACEBOOK", "https://facebook.com/watch?v=13", null));
  }

  @Test
  void explicitPostIdAndUrlIdentifyTheSamePostWithoutTrustingClientAliases() {
    assertThat(
            CollaborationExecution.postKey(
                "TIKTOK", "https://www.tiktok.com/@test/video/123", null))
        .isEqualTo(
            CollaborationExecution.postKey(
                "TIKTOK", "https://www.tiktok.com/@other/video/123?utm_source=foo", "123"));
    assertThatThrownBy(
            () ->
                CollaborationExecution.postKey(
                    "TIKTOK", "https://www.tiktok.com/@test/video/123", "999"))
        .isInstanceOf(com.influencermatch.backend.exception.ValidationException.class);
  }

  @Test
  void fractionalRevisionIsRejectedRatherThanTruncated() {
    assertThatThrownBy(
            () ->
                json.readValue(
                    "{\"expectedRevision\":1.5,\"url\":\"https://content.test\",\"source\":\"CREATOR_PORTAL\"}",
                    ExecutionDtos.Submission.class))
        .isInstanceOf(com.fasterxml.jackson.core.JsonProcessingException.class);
  }

  @Test
  void negativeRoiRemainsNegativeWithoutClipping() {
    var data = input();
    ((com.fasterxml.jackson.databind.node.ObjectNode) data).put("revenue", 500);
    assertThat(OutcomeFinance.calculate(json, data).path("roi").decimalValue())
        .isEqualByComparingTo("-0.5");
  }

  @Test
  void equivalentTimezoneOffsetsDescribeTheSameMeasurementPeriod() {
    var data = input();
    ((com.fasterxml.jackson.databind.node.ObjectNode) data)
        .put("periodStart", "2026-11-01T07:00:00+07:00")
        .put("periodEnd", "2026-11-02T07:00:00+07:00");
    assertThat(OutcomeFinance.calculate(json, data).path("roas").decimalValue())
        .isEqualByComparingTo("5");
  }

  @Test
  void malformedFinancialPeriodIsRejected() {
    var data = input();
    ((com.fasterxml.jackson.databind.node.ObjectNode) data).put("periodStart", "not-a-date");
    assertThatThrownBy(() -> OutcomeFinance.calculate(json, data))
        .isInstanceOf(com.influencermatch.backend.exception.ValidationException.class);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {
      "-0.01", "0.001", "100000000000000000", "\"1000\"", "true"})
  void invalidFinancialAmountsAreRejectedThroughCalculation(String amount) throws Exception {
    var data = input();
    ((com.fasterxml.jackson.databind.node.ObjectNode) data.path("costs").get(0))
        .set("amount", json.readTree(amount));
    assertThatThrownBy(() -> OutcomeFinance.calculate(json, data))
        .isInstanceOf(com.influencermatch.backend.exception.ValidationException.class);
  }

  @Test
  void aggregateCostCannotOverflowSupportedMoneyPrecision() {
    var data = input();
    var costs = ((com.fasterxml.jackson.databind.node.ObjectNode) data).putArray("costs");
    costs.addObject().put("description", "First").put("amount", new java.math.BigDecimal("99999999999999999.99"));
    costs.addObject().put("description", "Second").put("amount", new java.math.BigDecimal("0.01"));
    assertThatThrownBy(() -> OutcomeFinance.calculate(json, data))
        .isInstanceOf(com.influencermatch.backend.exception.ValidationException.class)
        .hasMessageContaining("amount");
  }

  @Test
  void aggregateMetricsCannotOverflowLongRange() {
    var data = input();
    var posts = (com.fasterxml.jackson.databind.node.ArrayNode) data.path("posts");
    var post = (com.fasterxml.jackson.databind.node.ObjectNode) posts.get(0);
    post.put("views", Long.MAX_VALUE);
    posts.add(post.deepCopy().put("views", 1));
    assertThatThrownBy(() -> OutcomeFinance.calculate(json, data))
        .isInstanceOf(com.influencermatch.backend.exception.ValidationException.class)
        .hasMessageContaining("total exceeds");
  }

  @Test
  void zeroEngagementAndViewsExplainUnavailableRatios() {
    var data = input();
    var post = (com.fasterxml.jackson.databind.node.ObjectNode) data.path("posts").get(0);
    post.put("views", 0).put("likes", 0).put("comments", 0).put("shares", 0);
    var result = OutcomeFinance.calculate(json, data);
    assertThat(result.path("views").longValue()).isZero();
    for (var ratio : List.of("cpm", "cpe")) {
      assertThat(result.path(ratio).isNull()).isTrue();
      assertThat(result.path(ratio + "UnavailableReason").asText()).isEqualTo("INVALID_DENOMINATOR");
    }
    assertThat(result.path("roas").decimalValue()).isEqualByComparingTo("5");
    assertThat(result.path("roi").decimalValue()).isEqualByComparingTo("2");
  }

  @Test
  void sumsMultiplePostsAndCostsAndRoundsRatiosHalfUp() {
    var data = input();
    var posts = (com.fasterxml.jackson.databind.node.ArrayNode) data.path("posts");
    posts.add(posts.get(0).deepCopy());
    var costs = (com.fasterxml.jackson.databind.node.ArrayNode) data.path("costs");
    costs.addObject().put("description", "Delivery").put("amount", 2000);
    var before = data.deepCopy();
    var result = OutcomeFinance.calculate(json, data);
    assertThat(result.path("actualCost").decimalValue()).isEqualByComparingTo("3000");
    assertThat(result.path("views").longValue()).isEqualTo(4000);
    assertThat(result.path("roas").decimalValue()).isEqualByComparingTo("1.6667");
    assertThat(result.path("roi").decimalValue()).isEqualByComparingTo("0");
    assertThat(result.path("cpm").decimalValue()).isEqualByComparingTo("750");
    assertThat(result.path("cpe").decimalValue()).isEqualByComparingTo("15");
    assertThat(data).isEqualTo(before);
  }
}
