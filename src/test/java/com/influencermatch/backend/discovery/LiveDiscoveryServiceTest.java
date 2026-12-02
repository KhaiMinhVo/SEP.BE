package com.influencermatch.backend.discovery;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencermatch.backend.creator.client.CrawlerServiceClient;
import com.influencermatch.backend.creator.repository.CreatorRepository;
import com.influencermatch.backend.discovery.dto.*;
import com.influencermatch.backend.discovery.service.*;
import com.influencermatch.backend.relationship.service.CampaignOwnershipService;
import com.influencermatch.backend.support.TestActors;
import com.influencermatch.backend.user.enums.Role;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.data.domain.PageImpl;
import org.springframework.security.core.context.SecurityContextHolder;

class LiveDiscoveryServiceTest {
  CreatorDiscoveryService discovery;
  CrawlerServiceClient crawler;
  LiveDiscoveryStore store;
  LiveDiscoveryService service;
  ObjectMapper json;
  UUID campaign, request, creator, actor;
  Map<String, Object> row;

  @BeforeEach void setup() throws Exception {
    var user = TestActors.user(Role.BRAND);
    TestActors.authenticate(user);
    actor = user.getId();
    campaign = UUID.randomUUID(); request = UUID.randomUUID(); creator = UUID.randomUUID();
    discovery = mock(CreatorDiscoveryService.class);
    crawler = mock(CrawlerServiceClient.class);
    store = mock(LiveDiscoveryStore.class);
    json = new ObjectMapper();
    service = new LiveDiscoveryService(discovery, mock(CreatorRepository.class), crawler,
        store, mock(CampaignOwnershipService.class), json);
    row = new HashMap<>();
    row.put("status", "QUEUED"); row.put("crawler_task_id", UUID.randomUUID().toString());
    row.put("created_at", Timestamp.from(Instant.now().minusSeconds(10)));
    row.put("inactive_days", 90);
    row.put("parameters", json.writeValueAsString(new DiscoverySearchRequest()));
    row.put("targets", json.writeValueAsString(List.of(Map.of("creator_id", creator.toString(), "expected_external_id", "123"))));
    when(store.get(request, campaign, actor)).thenReturn(row);
    when(discovery.discoverCreators(eq(campaign), any())).thenReturn(new PageImpl<>(List.of()));
  }

  @AfterEach void cleanup() { SecurityContextHolder.clearContext(); }

  Map<String, Object> outcome(String status, int days) {
    var outcome = new HashMap<String, Object>();
    outcome.put("creatorId", creator.toString()); outcome.put("externalId", "123");
    outcome.put("status", status); outcome.put("databaseSynced", true);
    outcome.put("lastPostedAt", OffsetDateTime.now(ZoneOffset.UTC).minusDays(days).toString());
    outcome.put("allPostDatesKnown", true); outcome.put("unpinnedPostCount", 3);
    return outcome;
  }

  Map<String, Object> finish(Map<String, Object> outcome) {
    when(crawler.discoveryRefreshStatus(any())).thenReturn(Map.of("status", "COMPLETED", "result", Map.of("results", List.of(outcome))));
    return service.status(campaign, request);
  }

  @Test void onlyFreshlyPersistedAccountsAreReturnedWithUpdatedMetrics() {
    var candidate = mock(HybridDiscoveryCreatorProjection.class);
    when(candidate.getCreatorId()).thenReturn(creator);
    when(candidate.getFollowers()).thenReturn(45678L);
    when(store.hasFreshSnapshot(eq(creator), any())).thenReturn(true);
    when(discovery.discoverCreators(eq(campaign), any())).thenReturn(new PageImpl<>(List.of(candidate)));
    var result = finish(outcome("ACTIVE", 2));
    var page = (Map<?, ?>) result.get("result");
    var cards = (List<?>) page.get("content");
    assertThat(cards).hasSize(1);
    assertThat(((Map<?, ?>) cards.getFirst()).get("followers")).isEqualTo(45678L);
    verify(store, never()).hideInactive(any(), any(), anyInt());
    verify(store).complete(eq(request), anyString(), anyString());
  }

  @Test void successfulCrawlerResponseWithoutLocalDbUpdateDoesNotExposeStaleCard() {
    var result = finish(outcome("ACTIVE", 2));
    assertThat(((Map<?, ?>) result.get("result")).get("totalElements")).isEqualTo(0);
    assertThat(result.get("unverified")).isEqualTo(1);
  }

  @Test void confirmedNinetyDayInactivityHidesAccountWithoutDeletingIt() {
    var result = finish(outcome("INACTIVE", 91));
    verify(store).hideInactive(creator, actor, 90);
    assertThat(result.get("hidden")).isEqualTo(1);
  }

  @Test void missingDatesAndWrongIdentityNeverHideAccounts() {
    var missingDates = outcome("INACTIVE", 120);
    missingDates.put("allPostDatesKnown", false);
    finish(missingDates);
    var wrongId = outcome("INACTIVE", 120);
    wrongId.put("externalId", "another-account");
    finish(wrongId);
    verify(store, never()).hideInactive(any(), any(), anyInt());
  }

  @Test void unavailableProfileDoesNotBecomeDeletedAccount() {
    var result = finish(Map.of("creatorId", creator.toString(), "status", "UNVERIFIED"));
    assertThat(result.get("unverified")).isEqualTo(1);
    verify(store, never()).hideInactive(any(), any(), anyInt());
  }

  @Test void runningJobsExposeProgressWithoutOldCards() {
    when(crawler.discoveryRefreshStatus(any())).thenReturn(Map.of("status", "RUNNING", "processed", 3, "total", 9));
    var result = service.status(campaign, request);
    assertThat(result).containsEntry("status", "RUNNING").containsEntry("processed", 3).doesNotContainKey("result");
    verifyNoInteractions(discovery);
  }

  @Test void pollingChecksOwnershipAndActor() {
    when(crawler.discoveryRefreshStatus(any())).thenReturn(Map.of("status", "RUNNING"));
    service.status(campaign, request);
    verify(store).get(request, campaign, actor);
  }

  @Test void emptyCandidatePoolDoesNotRequireCrawlerAvailability() {
    when(store.reserve(eq(request), eq(campaign), eq(actor), anyString(), anyString(), eq(90)))
        .thenReturn(new LiveDiscoveryStore.Reservation(request, true));
    row.put("targets", "[]");
    var result = service.start(campaign, request, new DiscoverySearchRequest());
    assertThat(result).containsEntry("status", "COMPLETED").containsEntry("total", 0);
    verifyNoInteractions(crawler);
  }
}
