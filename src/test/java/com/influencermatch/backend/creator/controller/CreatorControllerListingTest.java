package com.influencermatch.backend.creator.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.influencermatch.backend.creator.client.AiServiceClient;
import com.influencermatch.backend.creator.dto.CreatorListingProjection;
import com.influencermatch.backend.creator.repository.CreatorRepository;
import com.influencermatch.backend.creator.repository.PublicCreatorMetricRepository;
import com.influencermatch.backend.creator.service.CreatorService;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CreatorControllerListingTest {

  @Test
  void getAllCreatorsReturnsLatestProjectionWithCreatorType() {
    PublicCreatorMetricRepository metricRepository = mock(PublicCreatorMetricRepository.class);
    CreatorRepository creatorRepository = mock(CreatorRepository.class);
    AiServiceClient aiServiceClient = mock(AiServiceClient.class);
    CreatorService creatorService = mock(CreatorService.class);

    UUID metricId = UUID.randomUUID();
    UUID creatorId = UUID.randomUUID();
    LocalDateTime collectedAt = LocalDateTime.of(2026, 12, 23, 12, 0);

    CreatorListingProjection row = mock(CreatorListingProjection.class);
    when(row.getId()).thenReturn(metricId);
    when(row.getCreatorId()).thenReturn(creatorId);
    when(row.getDisplayName()).thenReturn("Minh Beauty");
    when(row.getUserName()).thenReturn("minhbeauty");
    when(row.getPlatform()).thenReturn("TIKTOK");
    when(row.getCreatorType()).thenReturn("KOC");
    when(row.getNiche()).thenReturn("Beauty");
    when(row.getFollowers()).thenReturn(45_000L);
    when(row.getEngagementRate()).thenReturn(new BigDecimal("4.2500"));
    when(row.getFreshnessStatus()).thenReturn("FRESH");
    when(row.getCollectedAt()).thenReturn(collectedAt);
    when(row.getSourceType()).thenReturn("AUTHORIZED");
    when(row.getVerifiedByInfluencerMatch()).thenReturn(true);

    when(metricRepository.findLatestVisibleForListing()).thenReturn(List.of(row));

    CreatorController controller =
        new CreatorController(metricRepository, creatorRepository, aiServiceClient, creatorService);
    var response = controller.getAllCreators();

    verify(metricRepository).findLatestVisibleForListing();
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().data()).hasSize(1);

    CreatorListingProjection.Item item = response.getBody().data().get(0);
    assertThat(item.id()).isEqualTo(metricId);
    assertThat(item.creatorId()).isEqualTo(creatorId);
    assertThat(item.creatorType()).isEqualTo("KOC");
    assertThat(item.niche()).isEqualTo("Beauty");
    assertThat(item.followers()).isEqualTo(45_000L);
    assertThat(item.verifiedByInfluencerMatch()).isTrue();
    assertThat(item.collectedAt()).isEqualTo(collectedAt);
  }
}
