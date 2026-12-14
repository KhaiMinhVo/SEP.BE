package com.influencermatch.backend.creator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.influencermatch.backend.creator.dto.CreatorIngestionRequest;
import com.influencermatch.backend.creator.dto.PostDto;
import com.influencermatch.backend.storage.CloudinaryStorageService;
import com.influencermatch.backend.support.PostgresApiTestSupport;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = {
    "CREATOR_INGESTION_API_KEY=tc05-ingest-key",
    "application.brand-embedding.enabled=false",
    "application.campaign-embedding.enabled=false"
})
class CreatorIngestReceiptPostgresTest extends PostgresApiTestSupport {
  @MockBean CloudinaryStorageService media;

  @Test void repeatedAccountCollectionAndLostAcknowledgmentKeepOneCreatorAndCurrentMetrics() throws Exception {
    when(media.uploadFromUrl(anyString(), anyString(), anyString())).thenReturn(Optional.empty());
    var payload = CreatorIngestionRequest.builder()
        .platform("TIKTOK").externalId("6578074642215862273").userName("@skincarecungquin")
        .displayName("Quin TC05").creatorType("KOC").followers(77100L)
        .avatarUrl("https://example.test/avatar.jpg").category("BEAUTY").niche("SKINCARE")
        .dataConfidence(new BigDecimal("0.65")).avgViews(new BigDecimal("1000"))
        .avgLikes(new BigDecimal("100")).engagementRate(new BigDecimal("0.005"))
        .crawlRunId("CR-TC05-FIRST").observedAt(LocalDateTime.of(2026, 12, 4, 11, 55))
        .recentPosts(List.of(PostDto.builder().platformPostId("tc05-post").caption("Review skincare")
            .postUrl("https://www.tiktok.com/@skincarecungquin/video/123").build()))
        .build();
    JsonNode first = ingest(payload);
    assertThat(first.path("status").asText()).isEqualTo("SUCCESS");
    assertThat(first.path("operation").asText()).isEqualTo("CREATED");
    assertThat(first.path("freshnessStatus").asText()).isEqualTo("FRESH");
    String creatorId = first.path("creatorId").asText();
    String metricId = first.path("metricId").asText();
    assertThat(creatorId).isNotBlank();
    assertThat(metricId).isNotBlank();

    clearInvocations(media);
    JsonNode retry = ingest(payload);
    assertThat(retry.path("status").asText()).isEqualTo("SKIPPED");
    assertThat(retry.path("operation").asText()).isEqualTo("UNCHANGED");
    assertThat(retry.path("creatorId").asText()).isEqualTo(creatorId);
    assertThat(retry.path("metricId").asText()).isEqualTo(metricId);
    verifyNoInteractions(media);

    jdbc.update("update public_creator_metric set freshness_status='STALE' where creator_id=?::uuid", creatorId);
    var second = payload.toBuilder().crawlRunId("CR-TC05-SECOND").followers(77200L)
        .observedAt(payload.getObservedAt().plusMinutes(1)).build();
    JsonNode fresh = ingest(second);
    assertThat(fresh.path("status").asText()).isEqualTo("SUCCESS");
    assertThat(fresh.path("operation").asText()).isEqualTo("UPDATED");
    assertThat(fresh.path("freshnessStatus").asText()).isEqualTo("FRESH");
    assertThat(fresh.path("creatorId").asText()).isEqualTo(creatorId);
    assertThat(jdbc.queryForObject("select count(*) from creator where platform='TIKTOK' and external_id=?",
        Integer.class, payload.getExternalId())).isEqualTo(1);
    assertThat(jdbc.queryForObject("select count(*) from public_creator_metric where creator_id=?::uuid",
        Integer.class, creatorId)).isEqualTo(1);
    assertThat(jdbc.queryForObject("select followers from public_creator_metric where creator_id=?::uuid",
        Long.class, creatorId)).isEqualTo(77200L);
    assertThat(jdbc.queryForObject("select freshness_status from public_creator_metric where creator_id=?::uuid",
        String.class, creatorId)).isEqualTo("FRESH");
    assertThat(jdbc.queryForObject("select crawl_run_id from public_creator_metric where creator_id=?::uuid",
        String.class, creatorId)).isEqualTo("CR-TC05-SECOND");
    assertThat(jdbc.queryForObject("select count(*) from post where creator_id=?::uuid",
        Integer.class, creatorId)).isEqualTo(1);
  }

  private JsonNode ingest(CreatorIngestionRequest request) throws Exception {
    return call(null, post("/creators/ingest").header("X-Service-Key", "tc05-ingest-key"), request, 200).path("data");
  }
}
