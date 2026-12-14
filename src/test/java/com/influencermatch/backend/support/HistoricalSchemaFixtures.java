package com.influencermatch.backend.support;

import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;

/** Copies fixtures into an older schema without assuming current column count or order. */
public final class HistoricalSchemaFixtures {
  private HistoricalSchemaFixtures() {}

  public static void migrateAllResolved(org.flywaydb.core.Flyway flyway) {
    var pending = flyway.info().pending();
    org.assertj.core.api.Assertions.assertThat(pending).isNotEmpty();
    var latest = java.util.Arrays.stream(pending).map(org.flywaydb.core.api.MigrationInfo::getVersion)
        .filter(java.util.Objects::nonNull).max(java.util.Comparator.naturalOrder()).orElseThrow();
    org.assertj.core.api.Assertions.assertThat(flyway.migrate().migrationsExecuted).isEqualTo(pending.length);
    org.assertj.core.api.Assertions.assertThat(flyway.info().current().getVersion()).isEqualTo(latest);
    org.assertj.core.api.Assertions.assertThat(flyway.info().pending()).isEmpty();
    org.assertj.core.api.Assertions.assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
  }

  public static void copyUsers(JdbcTemplate jdbc, String schema, String predicate, Object... args) {
    if (!schema.matches("[a-zA-Z0-9_]+")) throw new IllegalArgumentException("Invalid test schema");
    var columns = jdbc.queryForList(
        "select old.column_name from information_schema.columns old join information_schema.columns current"
            + " on current.table_schema='public' and current.table_name=old.table_name"
            + " and current.column_name=old.column_name where old.table_schema=? and old.table_name='user'"
            + " order by old.ordinal_position", String.class, schema);
    if (columns.isEmpty()) throw new IllegalStateException("Historical user schema is missing");
    String names = columns.stream().map(c -> "\"" + c + "\"").collect(Collectors.joining(","));
    jdbc.update("insert into " + schema + ".\"user\" (" + names + ") select " + names
        + " from public.\"user\" where " + predicate, args);
  }
}
