package com.influencermatch.backend.cooperation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencermatch.backend.cooperation.CooperationDtos.Kpi;
import com.influencermatch.backend.exception.ValidationException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

public final class KpiMetrics {
  private KpiMetrics() {}
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final List<String> TYPES = List.of("VIEWS","LIKES","COMMENTS","SHARES","CLICKS");

  public static List<Kpi> normalize(List<Kpi> values, String type, Long target) {
    var legacy = type == null ? List.<Kpi>of() : List.of(new Kpi(type,target));
    if ((type == null) != (target == null) || (type != null && values != null && !legacy.equals(values)))
      throw new ValidationException("Conflicting KPI fields");
    var entries = values == null ? legacy : values;
    Set<String> seen = new HashSet<>();
    for (var k : entries) {
      if (k == null || k.type() == null || !TYPES.contains(k.type()) || !seen.add(k.type())
          || k.target() == null || k.target() <= 0)
        throw new ValidationException("Invalid or duplicate KPI");
    }
    return entries.stream().sorted(Comparator.comparingInt(k -> TYPES.indexOf(k.type()))).toList();
  }

  public static List<Kpi> read(Map<String,?> row) {
    Object raw = row.get("kpis");
    if (raw == null) raw = row.get("committed_kpis");
    if (raw != null) {
      try {
        var data = raw instanceof Collection<?> ? JSON.valueToTree(raw) : JSON.readTree(raw.toString());
        return Arrays.asList(JSON.treeToValue(data, Kpi[].class));
      } catch (Exception e) { throw new IllegalStateException("Invalid KPI data", e); }
    }
    for (String prefix : List.of("kpi_", "committed_kpi_", "kpi")) {
      var type = row.get(prefix + (prefix.equals("kpi") ? "Type" : "type"));
      var target = row.get(prefix + (prefix.equals("kpi") ? "Target" : "target"));
      if (type != null && target instanceof Number n) return List.of(new Kpi(type.toString(), n.longValue()));
      if (type != null && target instanceof String str && str.matches("[0-9]+"))
        return List.of(new Kpi(type.toString(), Long.valueOf(str)));
    }
    return List.of();
  }

  public static Map<String,BigDecimal> targets(Map<String,?> row) {
    Map<String,BigDecimal> values = new LinkedHashMap<>();
    for (var k : read(row)) if (k.target() > 0 && TYPES.contains(k.type()))
      values.put(k.type(), BigDecimal.valueOf(k.target()));
    return values;
  }

  public static JsonNode calculation(Object value) {
    try { return value == null ? null : JSON.readTree(value.toString()); }
    catch (java.io.IOException e) { throw new IllegalStateException(e); }
  }

  public static String summary(Map<String,?> row) {
    return targets(row).entrySet().stream()
        .map(entry -> entry.getKey() + " ≥ " + entry.getValue().toPlainString())
        .collect(java.util.stream.Collectors.joining(" · "));
  }

  public static String describe(Map<String,?> row) {
    return read(row).stream().map(k -> (switch (k.type()) {
      case "VIEWS" -> "Lượt xem";
      case "LIKES" -> "Lượt thích";
      case "COMMENTS" -> "Bình luận";
      case "SHARES" -> "Chia sẻ";
      default -> "Lượt nhấp";
    }) + " >= " + String.format(Locale.forLanguageTag("vi-VN"), "%,d", k.target()))
        .collect(java.util.stream.Collectors.joining("; "));
  }

  public static Map<String,Object> results(Map<String,?> row, JsonNode calc) {
    List<Map<String,Object>> rows = new ArrayList<>();
    int measured = 0, achieved = 0;
    for (var k : read(row)) {
      var value = calc == null ? null : calc.get(k.type().toLowerCase(Locale.ROOT));
      boolean available = value != null && value.isNumber() && value.decimalValue().signum() >= 0;
      boolean met = available && value.decimalValue().compareTo(BigDecimal.valueOf(k.target())) >= 0;
      var item = new LinkedHashMap<String,Object>();
      item.put("type", k.type());
      item.put("target", k.target());
      item.put("actual", available ? value.longValue() : null);
      item.put("completionPercent", available ? value.decimalValue().movePointRight(2)
          .divide(BigDecimal.valueOf(k.target()), 2, RoundingMode.HALF_UP) : null);
      item.put("status", !available ? "UNAVAILABLE" : met ? "ACHIEVED" : "NOT_ACHIEVED");
      if (available) measured++;
      if (met) achieved++;
      rows.add(item);
    }
    var result = new LinkedHashMap<String,Object>();
    result.put("kpiResults",rows);
    result.put("totalKpis",rows.size());
    result.put("evaluatedKpis",measured);
    result.put("achievedKpis",achieved);
    result.put("kpiAchievementRate",measured == 0 ? null : BigDecimal.valueOf(achieved)
        .divide(BigDecimal.valueOf(measured),10,RoundingMode.HALF_UP));
    return result;
  }
}
