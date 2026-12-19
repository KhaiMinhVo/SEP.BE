package com.influencermatch.backend.creator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.influencermatch.backend.creator.dto.CreatorIngestionRequest;
import com.influencermatch.backend.discovery.service.CreatorDiscoveryContract;
import com.influencermatch.backend.support.PostgresApiTestSupport;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/** TC-153 and TC-158: real database preservation across a rejected ingestion request. */
@TestPropertySource(properties = "CREATOR_INGESTION_API_KEY=isolated-preservation-fixture")
class NgocDataPreservationPostgresTest extends PostgresApiTestSupport {
  @Test
  void invalidRefreshPreservesValidatedCreatorIdsCountAndEveryStoredMetric() throws Exception {
    List<UUID> ids = new ArrayList<>();
    CreatorIngestionRequest last = null;
    for (int i = 0; i < 3; i++) {
      last = CreatorIngestionRequest.builder()
          .contractVersion(CreatorDiscoveryContract.DEFINITION.version())
          .engagementRateUnit("PERCENT").engagementRate(new BigDecimal("5"))
          .platform("TIKTOK").externalId("preservation-" + UUID.randomUUID())
          .userName("preservation-" + UUID.randomUUID()).displayName("Isolated NFR fixture")
          .followers(25000L + i).creatorType("KOC").category("BEAUTY").niche("SKINCARE")
          .build();
      var response = call(null, post("/creators/ingest")
          .header("X-Service-Key", "isolated-preservation-fixture"), last, 200).path("data");
      UUID id = UUID.fromString(response.path("creatorId").asText());
      ids.add(id);
      jdbc.update("update public_creator_metric set quality_reviewed_at=now() where creator_id=?", id);
    }
    var before = snapshot(ids);
    assertThat(before).hasSize(3);
    var validated = jdbc.queryForObject(
        "select count(*) from public_creator_metric where quality_reviewed_at is not null and creator_id in (?,?,?)",
        Integer.class, ids.get(0), ids.get(1), ids.get(2));
    assertThat(validated).isEqualTo(3);
    call(null, post("/creators/ingest").header("X-Service-Key", "isolated-preservation-fixture"),
        last.toBuilder().contractVersion("unsupported-future-contract").followers(1L).build(), 400);
    var after = snapshot(ids);
    assertThat(after).containsExactlyElementsOf(before);
    System.out.println("TC-153 TC-158 PRESERVATION " + json.writeValueAsString(
        java.util.Map.of("ids", ids, "beforeCount", before.size(), "afterCount", after.size(),
            "lost", 0, "metricsUnchanged", true, "before", before, "after", after)));
  }

  private List<String> snapshot(List<UUID> ids) {
    return jdbc.queryForList("select jsonb_build_object('creator',to_jsonb(c),'metrics',to_jsonb(m))::text "
        + "from creator c join public_creator_metric m on m.creator_id=c.id "
        + "where c.id in (?,?,?) order by c.id", String.class, ids.get(0), ids.get(1), ids.get(2));
  }
}
