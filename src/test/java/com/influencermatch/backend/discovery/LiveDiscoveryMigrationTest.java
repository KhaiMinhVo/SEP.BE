package com.influencermatch.backend.discovery;

import static org.assertj.core.api.Assertions.*;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class LiveDiscoveryMigrationTest {
  @Test void upgradesExistingV62DatabaseToV64AndValidatesChecksums() {
    try (var database = new PostgreSQLContainer<>(DockerImageName.parse("pgvector/pgvector:pg16")
        .asCompatibleSubstituteFor("postgres"))) {
      database.start();
      var source = new DriverManagerDataSource(database.getJdbcUrl(), database.getUsername(), database.getPassword());
      var old = Flyway.configure().dataSource(source).locations("classpath:db/migration").target("62").load();
      old.migrate();
      assertThat(old.info().current().getVersion().toString()).isEqualTo("62");
      var jdbc = new JdbcTemplate(source);
      jdbc.execute("CREATE TABLE migration_preservation_probe(id integer PRIMARY KEY, value text)");
      jdbc.update("INSERT INTO migration_preservation_probe VALUES(1,'keep-existing-data')");

      var upgrade = Flyway.configure().dataSource(source).locations("classpath:db/migration").target("64").load();
      var pending = upgrade.info().pending();
      assertThat(pending).extracting(m -> m.getVersion().toString()).contains("63", "64");
      assertThat(upgrade.migrate().migrationsExecuted).isEqualTo(pending.length);
      upgrade.validate();
      assertThat(upgrade.info().current().getVersion().toString()).isEqualTo("64");
      assertThat(jdbc.queryForList("SELECT column_name FROM information_schema.columns "
          + "WHERE table_schema='public' AND table_name='public_creator_metric'", String.class)).contains("bio", "content_summary");
      assertThat(jdbc.queryForObject("SELECT value FROM migration_preservation_probe WHERE id=1", String.class))
          .isEqualTo("keep-existing-data");
      assertThat(jdbc.queryForList("SELECT column_name FROM information_schema.columns "
          + "WHERE table_schema='public' AND table_name='discovery_live_request'", String.class))
          .contains("id", "campaign_id", "actor_id", "targets", "checks", "result", "status");
      assertThat(jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history WHERE version='64' AND success", Integer.class))
          .isEqualTo(1);
      assertThat(upgrade.migrate().migrationsExecuted).isZero();
    }
  }
}
