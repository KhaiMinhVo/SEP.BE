package com.influencermatch.backend.config;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.influencermatch.backend.support.PostgresApiTestSupport;
import com.influencermatch.backend.user.enums.Role;
import jakarta.persistence.EntityManagerFactory;
import java.util.*;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = {
    "application.brand-embedding.enabled=false", "application.campaign-embedding.enabled=false",
    "spring.jpa.properties.hibernate.generate_statistics=true",
    "logging.level.org.hibernate.stat=OFF",
    "logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=OFF"
})
class ReadPerformancePostgresTest extends PostgresApiTestSupport {
  @Autowired EntityManagerFactory entityManagerFactory;

  @Test void campaignListLoadsLatestContextInOneQueryAndMatchesDetailMetadata() throws Exception {
    var user = account(Role.BRAND);
    var brand = createBrand(user);
    var ids = new ArrayList<UUID>();
    for (int i = 0; i < 12; i++) {
      var campaign = createCampaign(user, brand);
      ids.add(campaign);
      for (int version = 1; version <= 3; version++) {
        var context = UUID.randomUUID();
        jdbc.update("insert into campaign_context(id,campaign_id,context_version,context_data,active,"
            + "embedding_source_context_id,created_at,updated_at) values(?,?,?,'{}',false,?,now(),now())",
            context, campaign, version, context);
        if (version == 3 && i % 2 == 0) {
          jdbc.update("insert into campaign_embedding_job(id,context_id,model_id,model_version,status,"
              + "next_attempt_at,ready_at,created_at,updated_at) values(?,?,"
              + "'bkai-foundation-models/vietnamese-bi-encoder','m3-embed-v1','READY',now(),now(),now(),now())",
              UUID.randomUUID(), context);
        }
      }
    }
    var token = jwt.generateToken(user);
    var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
    statistics.clear();
    var page = callToken(token, get("/brands/" + brand + "/campaigns").param("size", "20"), null, 200)
        .path("data");
    long statements = statistics.getPrepareStatementCount();
    assertThat(page.path("items")).hasSize(12);
    // Includes authentication and ownership reads; must not grow by two per campaign.
    assertThat(statements).as("Hibernate statements for 12 campaigns").isLessThanOrEqualTo(10);
    for (var item : page.path("items")) {
      var detail = callToken(token, get("/campaigns/" + item.path("id").asText()), null, 200).path("data");
      assertThat(item).isEqualTo(detail);
      assertThat(item.path("contextVersion").asInt()).isEqualTo(3);
    }
    System.out.println("PERF campaign list: 12 items, Hibernate statements=" + statements);
  }

  @Test void monthlyGrowthAggregateHonorsBoundaries() {
    var one = account(Role.BRAND);
    var two = account(Role.BRAND);
    var outside = account(Role.BRAND);
    jdbc.update("update \"user\" set created_at='2001-02-01 00:00:00' where id=?", one.getId());
    jdbc.update("update \"user\" set created_at='2001-03-31 23:59:59' where id=?", two.getId());
    jdbc.update("update \"user\" set created_at='2001-04-01 00:00:00' where id=?", outside.getId());
    var rows = users.countMonthlyGrowth(java.time.LocalDateTime.parse("2001-02-01T00:00:00"),
        java.time.LocalDateTime.parse("2001-04-01T00:00:00"));
    assertThat(rows).extracting(r -> r.getMonth() + ":" + r.getTotal())
        .containsExactlyInAnyOrder("2001-02:1", "2001-03:1");
  }

  @Test void adminBrandListUsesBatchContextAndEmbeddingReads() throws Exception {
    var expected = new HashMap<String, com.fasterxml.jackson.databind.JsonNode>();
    for (int i = 0; i < 8; i++) {
      var owner = account(Role.BRAND);
      var id = createBrand(owner);
      expected.put(id.toString(), call(owner, get("/brands/" + id), null, 200).path("data"));
    }
    var admin = account(Role.ADMIN);
    var token = jwt.generateToken(admin);
    var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
    int checked = 0;
    int totalPages = 1;
    for (int pageNumber = 0; pageNumber < totalPages; pageNumber++) {
      statistics.clear();
      var page = callToken(token, get("/brands").param("size", "100")
          .param("page", Integer.toString(pageNumber)), null, 200).path("data");
      long statements = statistics.getPrepareStatementCount();
      assertThat(statements).as("Hibernate statements for admin brand list page %s", pageNumber)
          .isLessThanOrEqualTo(10);
      totalPages = page.path("totalPages").asInt();
      for (var item : page.path("items")) {
        var detail = expected.get(item.path("id").asText());
        if (detail != null) {
          assertThat(item).isEqualTo(detail);
          checked++;
        }
      }
    }
    assertThat(checked).isEqualTo(8);
    System.out.println("PERF brand list: verified fixtures=" + checked + ", pages=" + totalPages);
  }
}
