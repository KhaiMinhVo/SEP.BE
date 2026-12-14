package com.influencermatch.backend.campaign;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencermatch.backend.billing.service.SubscriptionService;
import com.influencermatch.backend.brand.model.BrandProfile;
import com.influencermatch.backend.brand.service.BrandService;
import com.influencermatch.backend.campaign.model.Campaign;
import com.influencermatch.backend.campaign.repository.*;
import com.influencermatch.backend.campaign.service.CampaignService;
import com.influencermatch.backend.creator.dto.*;
import com.influencermatch.backend.creator.model.*;
import com.influencermatch.backend.creator.repository.*;
import com.influencermatch.backend.discovery.dto.*;
import com.influencermatch.backend.discovery.service.CreatorDiscoveryService;
import com.influencermatch.backend.exception.*;
import com.influencermatch.backend.support.TestActors;
import com.influencermatch.backend.user.enums.Role;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.*;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

class CampaignDiscoveryMappingTest {
  final CampaignRepository campaigns = mock(CampaignRepository.class);
  final BrandService brands = mock(BrandService.class);
  final PublicCreatorMetricRepository metrics = mock(PublicCreatorMetricRepository.class);
  final PostRepository posts = mock(PostRepository.class);
  final CreatorDiscoveryService discovery = mock(CreatorDiscoveryService.class);
  final CampaignService service = new CampaignService(campaigns, mock(CampaignContextRepository.class),
      brands, mock(SubscriptionService.class), new ObjectMapper(), metrics, posts);
  Authentication auth;
  Campaign campaign;
  final Set<UUID> fallback = new HashSet<>();

  @BeforeEach void setup() {
    var owner = TestActors.user(Role.BRAND);
    auth = TestActors.authenticate(owner);
    campaign = Campaign.builder().id(UUID.randomUUID())
        .brandProfile(BrandProfile.builder().id(UUID.randomUUID()).user(owner).build())
        .budgetMin(new BigDecimal("100")).budgetMax(new BigDecimal("200")).build();
    when(campaigns.findById(campaign.getId())).thenReturn(Optional.of(campaign));
    ReflectionTestUtils.setField(service, "discovery", discovery);
  }
  @AfterEach void clear() { SecurityContextHolder.clearContext(); }

  PublicCreatorMetric candidate(String name, String actual, String minimum, String maximum) {
    var creator = Creator.builder().id(UUID.randomUUID()).platform("TIKTOK").userName(name).displayName(name).build();
    return PublicCreatorMetric.builder().id(UUID.randomUUID()).creator(creator).followers(10000L)
        .actualFee(actual == null ? null : new BigDecimal(actual))
        .estimatedFeeMin(minimum == null ? null : new BigDecimal(minimum))
        .estimatedFeeMax(maximum == null ? null : new BigDecimal(maximum)).build();
  }
  void ranked(PublicCreatorMetric... entries) {
    var rows = new ArrayList<HybridDiscoveryCreatorProjection>();
    for (var entry : entries) {
      var row = mock(HybridDiscoveryCreatorProjection.class);
      when(row.getId()).thenReturn(entry.getId());
      when(row.getCreatorId()).thenReturn(entry.getCreator().getId());
      when(row.getIsSimilarFallback()).thenReturn(fallback.contains(entry.getCreator().getId()));
      when(row.getExpansionReasons()).thenReturn(List.of());
      rows.add(row);
    }
    when(discovery.discoverCreators(eq(campaign.getId()), any())).thenReturn(new PageImpl<>(rows));
    var reversed = new ArrayList<>(List.of(entries)); Collections.reverse(reversed);
    when(metrics.findAllById(any())).thenReturn(reversed);
  }
  List<UUID> ordered(String sort, PublicCreatorMetric... entries) {
    ranked(entries);
    return service.discoverCreators(campaign.getId(), CreatorDiscoveryFilterRequest.builder().sortBy(sort).build(),
        PageRequest.of(0, 10), auth).items().stream().map(CreatorDiscoveryResponse::creatorId).toList();
  }

  @Test @DisplayName("discoverCreators UTCID01 [N]: Retrieval ranking and recent posts survive repository reordering")
  void preservesRankingAndMapsRecentPosts() {
    var first = candidate("first", "100", null, null);
    var second = candidate("second", "200", null, null);
    ranked(first, second);
    when(posts.findByCreatorIdIn(any())).thenReturn(List.of(Post.builder().creator(first.getCreator())
        .platformPostId("post-1").postUrl("https://example.test/post-1").caption("Review").views(100L).build()));
    var result = service.discoverCreators(campaign.getId(), new CreatorDiscoveryFilterRequest(), PageRequest.of(0, 10), auth);
    assertThat(result.items()).extracting(CreatorDiscoveryResponse::creatorId)
        .containsExactly(first.getCreator().getId(), second.getCreator().getId());
    assertThat(result.items().getFirst().recentPosts()).singleElement()
        .satisfies(p -> assertThat(p.getPlatformPostId()).isEqualTo("post-1"));
    assertThat(result.items().get(1).recentPosts()).isEmpty();
    verify(posts).findByCreatorIdIn(List.of(first.getCreator().getId(), second.getCreator().getId()));
  }

  @Test @DisplayName("discoverCreators UTCID02 [N]: Empty discovery does not read posts")
  void emptyRankingHasZeroResultsAndNoPostRead() {
    ranked();
    var result = service.discoverCreators(campaign.getId(), new CreatorDiscoveryFilterRequest(), PageRequest.of(0, 10), auth);
    assertThat(result.items()).isEmpty(); assertThat(result.totalElements()).isZero();
    verifyNoInteractions(posts);
  }

  @Test @DisplayName("discoverCreators UTCID03 [B]: Offset beyond total returns empty content and real total")
  void offsetBeyondTotalReturnsEmptyPage() {
    ranked(candidate("only", "100", null, null));
    var result = service.discoverCreators(campaign.getId(), new CreatorDiscoveryFilterRequest(), PageRequest.of(2, 10), auth);
    assertThat(result.items()).isEmpty(); assertThat(result.totalElements()).isEqualTo(1);
  }

  @Test @DisplayName("discoverCreators UTCID04 [A]: Missing campaign never reaches discovery")
  void missingCampaignFailsBeforeDiscovery() {
    when(campaigns.findById(campaign.getId())).thenReturn(Optional.empty());
    assertThatThrownBy(() -> service.discoverCreators(campaign.getId(), PageRequest.of(0, 10), auth))
        .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.CAMPAIGN_NOT_FOUND));
    verifyNoInteractions(discovery, metrics, posts);
  }

  @Test @DisplayName("discoverCreators UTCID05 [A]: Foreign campaign access fails before catalogue reads")
  void deniedCampaignAccessDoesNotReachDiscovery() {
    when(brands.requireAccessible(campaign.getBrandProfile().getId(), auth)).thenThrow(new ForbiddenException("Foreign brand"));
    assertThatThrownBy(() -> service.discoverCreators(campaign.getId(), PageRequest.of(0, 10), auth))
        .isInstanceOf(ForbiddenException.class);
    verifyNoInteractions(discovery, metrics, posts);
  }

  @Test @DisplayName("discoverCreators UTCID06 [N]: Null filter builds default search request")
  void nullFilterCreatesDefaultRequest() {
    ranked();
    assertThat(service.discoverCreators(campaign.getId(), null, PageRequest.of(0, 10), auth).items()).isEmpty();
    var request = ArgumentCaptor.forClass(DiscoverySearchRequest.class);
    verify(discovery).discoverCreators(eq(campaign.getId()), request.capture());
    assertThat(request.getValue().getPage()).isZero();
    assertThat(request.getValue().getSize()).isEqualTo(50);
    assertThat(request.getValue().getKeyword()).isNull();
  }

  @Test @DisplayName("discoverCreators UTCID07 [N]: Official fee precedes cheaper estimated fee")
  void lowestFeePrefersOfficialFeeOverEstimate() {
    var estimated = candidate("estimate", null, "100", "100");
    var actual = candidate("actual", "200", null, null);
    assertThat(ordered("LOWEST_COMPARABLE_FEE", estimated, actual))
        .containsExactly(actual.getCreator().getId(), estimated.getCreator().getId());
  }

  @Test @DisplayName("discoverCreators UTCID08 [N]: Estimated fees sort by midpoint")
  void estimatedFeesSortByMidpoint() {
    var high = candidate("high", null, "100", "300");
    var low = candidate("low", null, "120", "160");
    assertThat(ordered("LOWEST_COMPARABLE_FEE", high, low))
        .containsExactly(low.getCreator().getId(), high.getCreator().getId());
  }

  @ParameterizedTest(name = "discoverCreators {0}: budget fit")
  @CsvSource({"UTCID09, 100, 99, 0", "UTCID10, 201, 200, 1", "UTCID11, 110, 145, 1"})
  void budgetFitIncludesBoundsAndPrefersClosestMidpoint(String caseId, String firstFee, String secondFee, int firstIndex) {
    var first = candidate("first", firstFee, null, null); var second = candidate("second", secondFee, null, null);
    var ids = List.of(first.getCreator().getId(), second.getCreator().getId());
    assertThat(ordered("BUDGET_FIT", first, second)).as(caseId)
        .containsExactly(ids.get(firstIndex), ids.get(1 - firstIndex));
  }

  @Test @DisplayName("discoverCreators UTCID12 [N]: Exact match precedes cheaper fallback")
  void exactMatchPrecedesCheaperFallback() {
    var exact = candidate("exact", "200", null, null); var similar = candidate("similar", "50", null, null);
    fallback.add(similar.getCreator().getId());
    assertThat(ordered("LOWEST_COMPARABLE_FEE", similar, exact))
        .containsExactly(exact.getCreator().getId(), similar.getCreator().getId());
  }

  @Test @DisplayName("discoverCreators UTCID13 [B]: Final partial page retains total")
  void lastPartialPageReturnsThirdCandidateAndTotalThree() {
    var first = candidate("one", "100", null, null); var second = candidate("two", "150", null, null);
    var third = candidate("three", "200", null, null); ranked(first, second, third);
    var result = service.discoverCreators(campaign.getId(), new CreatorDiscoveryFilterRequest(), PageRequest.of(1, 2), auth);
    assertThat(result.items()).extracting(CreatorDiscoveryResponse::creatorId).containsExactly(third.getCreator().getId());
    assertThat(result.totalElements()).isEqualTo(3); assertThat(result.page()).isEqualTo(1);
  }
}
