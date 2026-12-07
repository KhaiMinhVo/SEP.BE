package com.influencermatch.backend.creator.metrics;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

record ChannelMetricResult(Value followers, Value views, Integer sampleSize) {
  enum Status { AVAILABLE, NO_DATA, PERMISSION_REQUIRED, FAILED }

  record Value(BigDecimal number, Status status, String source) {
    Value(BigDecimal number, Status status) {
      this(number, status, number == null ? null : "PLATFORM_API");
    }

    static Value unavailable(Status status) {
      return new Value(null, status);
    }

    static Value count(JsonNode node) {
      return node.isIntegralNumber() && node.canConvertToLong() && node.asLong() >= 0
          ? new Value(BigDecimal.valueOf(node.asLong()), Status.AVAILABLE)
          : unavailable(Status.NO_DATA);
    }
  }

  static ChannelMetricResult failed(Status status) {
    return new ChannelMetricResult(Value.unavailable(status), Value.unavailable(status), null);
  }

  static ChannelMetricResult noVideos(Value followers, String source) {
    return new ChannelMetricResult(followers, new Value(BigDecimal.ZERO, Status.AVAILABLE, source), 0);
  }

  static ChannelMetricResult aggregate(Value followers, List<Value> sample) {
    var measured = sample.stream().filter(value -> value.number() != null).toList();
    if (measured.isEmpty()) {
      var status = sample.stream().anyMatch(value -> value.status() == Status.PERMISSION_REQUIRED)
          ? Status.PERMISSION_REQUIRED
          : sample.stream().anyMatch(value -> value.status() == Status.FAILED)
              ? Status.FAILED : Status.NO_DATA;
      return new ChannelMetricResult(followers, Value.unavailable(status), null);
    }
    var sum = measured.stream().map(Value::number).reduce(BigDecimal.ZERO, BigDecimal::add);
    return new ChannelMetricResult(
        followers,
        new Value(sum.divide(BigDecimal.valueOf(measured.size()), 2, RoundingMode.HALF_UP), Status.AVAILABLE),
        measured.size());
  }
}
