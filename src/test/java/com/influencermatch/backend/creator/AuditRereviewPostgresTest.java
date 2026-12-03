package com.influencermatch.backend.creator;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.influencermatch.backend.creator.enums.MetricDataStatus;
import com.influencermatch.backend.creator.model.*;
import com.influencermatch.backend.creator.repository.*;
import com.influencermatch.backend.support.PostgresApiTestSupport;
import com.influencermatch.backend.user.enums.Role;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties={"application.brand-embedding.enabled=false",
    "application.campaign-embedding.enabled=false", "logging.level.org.springframework=WARN"})
class AuditRereviewPostgresTest extends PostgresApiTestSupport {
  @Autowired CreatorRepository creators;
  @Autowired PublicCreatorMetricRepository metrics;
  @Autowired PostRepository posts;
  @Autowired com.influencermatch.backend.taxonomy.repository.NicheRepository niches;

  @Test void rereviewCanReverseAnExclusionAndRejectsStaleDecisionWithoutDeletingEvidence() throws Exception {
    var manager=account(Role.DATA_MANAGER);
    if (niches.findByNameIgnoreCaseAndActiveTrue("Beauty").isEmpty()) {
      var niche=new com.influencermatch.backend.taxonomy.model.Niche();
      niche.setName("Beauty");niches.saveAndFlush(niche);
    }
    var creator=creators.saveAndFlush(Creator.builder().platform("TIKTOK")
        .externalId(UUID.randomUUID().toString()).userName("rereview-"+UUID.randomUUID()).build());
    var metric=metrics.saveAndFlush(PublicCreatorMetric.builder().creator(creator).creatorType("KOC")
        .niche("Beauty").category("BEAUTY").followers(49100L).dataConfidence(new BigDecimal("0.9"))
        .freshnessStatus(MetricDataStatus.FRESH).collectedAt(LocalDateTime.now().withNano(0)).build());
    posts.saveAndFlush(Post.builder().creator(creator).platformPostId("original")
        .caption("Original evidence").postedAt("2026-12-01").build());
    var current=call(manager,post("/data/quality/audit-review/statuses"),List.of(creator.getId()),200)
        .path("data").get(0);
    var request=new HashMap<String,Object>();
    request.put("expectedMetricId",current.path("metricId").asText());
    request.put("expectedCollectedAt",current.path("collectedAt").asText());
    request.put("action","EXCLUDE");request.put("creatorType","REJECTED");
    request.put("reason","Duplicate profile identified by channel evidence");
    var path="/data/quality/creators/"+creator.getId()+"/audit-review";
    var excluded=call(manager,put(path),request,200).path("data");
    assertThat(excluded.path("auditImpact").path("discoveryEligible").asBoolean()).isFalse();
    // Retrying an old form cannot overwrite the first decision.
    call(manager,put(path),request,409);
    request.put("expectedQualityReviewedAt",excluded.path("qualityReviewedAt").asText());
    request.put("action","KEEP");request.put("creatorType","KOC");request.put("niche","Beauty");
    request.put("reason","Rechecked platform ID and original posts; restore this profile");
    var restored=call(manager,put(path),request,200).path("data");
    assertThat(restored.path("creatorType").asText()).isEqualTo("KOC");
    assertThat(restored.path("auditImpact").path("discoveryEligible").asBoolean()).isTrue();
    call(manager,put(path),request,409);
    assertThat(posts.findByCreatorId(creator.getId())).hasSize(1);
    assertThat(metrics.findById(metric.getId()).orElseThrow().getFollowers()).isEqualTo(49100L);
    assertThat(jdbc.queryForObject("select count(*) from audit_log where entity_id=? and action in "
        + "('KEEP_AUDITED_CREATOR','EXCLUDE_AUDITED_CREATOR')",Integer.class,metric.getId())).isEqualTo(2);
  }
}
