package com.influencermatch.backend.discovery;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.influencermatch.backend.brand.model.BrandProfile;
import com.influencermatch.backend.campaign.enums.CampaignStatus;
import com.influencermatch.backend.campaign.model.Campaign;
import com.influencermatch.backend.campaign.repository.CampaignRepository;
import com.influencermatch.backend.creator.client.AiServiceClient;
import com.influencermatch.backend.creator.repository.PublicCreatorMetricRepository;
import com.influencermatch.backend.discovery.dto.*;
import com.influencermatch.backend.discovery.service.CreatorDiscoveryService;
import com.influencermatch.backend.exception.*;
import com.influencermatch.backend.support.TestActors;
import com.influencermatch.backend.user.enums.Role;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.security.core.context.SecurityContextHolder;

@ExtendWith(MockitoExtension.class)
class CreatorDiscoveryServiceTest {
  @Mock CampaignRepository campaigns;
  @Mock PublicCreatorMetricRepository metrics;
  @Mock AiServiceClient ai;
  @InjectMocks CreatorDiscoveryService service;
  Campaign campaign;

  @BeforeEach void setup() {
    var user = TestActors.user(Role.BRAND);
    TestActors.authenticate(user);
    campaign = Campaign.builder().id(UUID.randomUUID()).status(CampaignStatus.DRAFT)
        .brandProfile(BrandProfile.builder().user(user).build()).niches(List.of("BEAUTY"))
        .productService("Sunscreen").platforms(List.of("TIKTOK")).build();
  }
  @AfterEach void clear() { SecurityContextHolder.clearContext(); }
  void owned() { when(campaigns.findById(campaign.getId())).thenReturn(Optional.of(campaign)); }
  void emptyPool() {
    when(metrics.searchDiscoveryCreators(anyBoolean(), anyList(), anyBoolean(), anyList(),
        any(), any(), anyString(), anyString(), any(), any(), anyBoolean(), anyList(), anyList(), anyList(), any()))
        .thenReturn(Page.empty());
  }

  @ParameterizedTest
  @ValueSource(strings = {"negativeMin", "negativeMax", "followers", "tier", "engagement", "fee"})
  void rejectsInvalidFiltersBeforeEmbeddingOrSearch(String invalid) {
    owned();
    var request = new DiscoverySearchRequest();
    switch (invalid) {
      case "negativeMin" -> request.setMinFollowers(-1L);
      case "negativeMax" -> request.setMaxFollowers(-1L);
      case "followers" -> { request.setMinFollowers(2L); request.setMaxFollowers(1L); }
      case "tier" -> request.setTier("UNKNOWN");
      case "engagement" -> { request.setMinEr(BigDecimal.TEN); request.setMaxEr(BigDecimal.ONE); }
      case "fee" -> { request.setMinFee(BigDecimal.TEN); request.setMaxFee(BigDecimal.ONE); }
    }
    assertThatThrownBy(() -> service.discoverCreators(campaign.getId(), request))
        .isInstanceOf(BadRequestException.class);
    verifyNoInteractions(ai, metrics);
  }

  @ParameterizedTest
  @EnumSource(value = CampaignStatus.class, names = {"ARCHIVED", "CLOSED"})
  void terminalCampaignDoesNotSearchOrRequestEmbedding(CampaignStatus status) {
    owned(); campaign.setStatus(status);
    assertThatThrownBy(() -> service.discoverCreators(campaign.getId(), null))
        .isInstanceOfSatisfying(ConflictException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.CAMPAIGN_CONTEXT_NOT_READY));
    verifyNoInteractions(ai, metrics);
  }

  @Test void foreignBrandCannotReachEmbeddingOrCatalogue() {
    owned(); TestActors.authenticate(TestActors.user(Role.BRAND));
    assertThatThrownBy(() -> service.discoverCreators(campaign.getId(), null))
        .isInstanceOf(ForbiddenException.class);
    verifyNoInteractions(ai, metrics);
  }

  @Test void missingCampaignDoesNotReachExternalOrMetricDependencies() {
    assertThatThrownBy(() -> service.discoverCreators(campaign.getId(), null))
        .isInstanceOf(ResourceNotFoundException.class);
    verifyNoInteractions(ai, metrics);
  }

  @Test void creatorWithoutSearchPermissionFailsBeforeCampaignLookup() {
    TestActors.authenticate(TestActors.user(Role.CREATOR));
    assertThatThrownBy(() -> service.discoverCreators(campaign.getId(), null))
        .isInstanceOf(ForbiddenException.class);
    verifyNoInteractions(campaigns, ai, metrics);
  }

  @Test void emptyCampaignContextDoesNotSearchEntireCatalogue() {
    owned(); campaign.setNiches(List.of()); campaign.setProductService(null);
    var page = service.discoverCreators(campaign.getId(), null);
    assertThat(page.getContent()).isEmpty();
    assertThat(page.getTotalElements()).isZero();
    verifyNoInteractions(ai, metrics);
  }

  @Test void embeddingFailureKeepsLexicalSearchAndDoesNotMutateCallerFilters() {
    owned(); emptyPool();
    when(ai.getEmbedding(anyString())).thenThrow(new IllegalStateException("AI unavailable"));
    var request = DiscoverySearchRequest.builder().page(-1).size(100).keyword("custom topic")
        .similarityExpansion(true).minimumDataConfidence(BigDecimal.ZERO).build();
    var result = service.discoverCreators(campaign.getId(), request);
    assertThat(result.getNumber()).isZero();
    assertThat(result.getSize()).isEqualTo(50);
    var filters = ArgumentCaptor.forClass(DiscoverySearchRequest.class);
    verify(metrics, atLeastOnce()).searchDiscoveryCreators(anyBoolean(), anyList(), anyBoolean(), anyList(),
        any(), any(), eq("custom topic"), anyString(), isNull(), filters.capture(), anyBoolean(), anyList(), anyList(), anyList(), any());
    assertThat(filters.getAllValues().getFirst().isSimilarityExpansion()).isFalse();
    assertThat(filters.getAllValues()).allSatisfy(f -> assertThat(f.getMinimumDataConfidence()).isPositive());
    assertThat(request.isSimilarityExpansion()).isTrue();
    assertThat(request.getMinimumDataConfidence()).isEqualByComparingTo(BigDecimal.ZERO);
    assertThat(request.getPage()).isEqualTo(-1);
    assertThat(request.getSize()).isEqualTo(100);
  }
}
