package com.influencermatch.backend.creator.meta;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.influencermatch.backend.creator.model.*;
import com.influencermatch.backend.creator.repository.*;
import com.influencermatch.backend.exception.*;
import com.influencermatch.backend.support.PostgresApiTestSupport;
import com.influencermatch.backend.user.enums.*;
import com.influencermatch.backend.user.model.User;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@TestPropertySource(
    properties = {
      "application.meta.enabled=true",
      "application.channel-oauth.facebook-page-enabled=true",
      "application.channel-oauth.instagram-mode=VIA_FACEBOOK_PAGE",
      "application.instagram.enabled=false",
      "application.meta.app-id=123",
      "application.meta.app-secret=test-secret",
      "application.meta.login-config-id=456",
      "application.meta.instagram-page-login-config-id=789",
      "application.meta.graph-api-version=v24.0",
      "application.meta.redirect-uri=http://localhost:8080/api/v1/integrations/meta/callback",
      "application.meta.encryption-key=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=",
      "application.meta.cleanup-enabled=false"
    })
class MetaOAuthPostgresIntegrationTest extends PostgresApiTestSupport {
  @Test
  void cancelIsOwnerOnlyAndBlocksLateCallback() throws Exception {
    var s = start(creator, Map.of("platform", "FACEBOOK"));
    String path = "/creators/portal/accounts/connect/meta/sessions/" + s.id() + "/cancel";
    call(other, post(path), null, 404);
    assertThat(call(creator, post(path), null, 200).path("data").path("status").asText()).isEqualTo("FAILED");
    call(creator, post(path), null, 200);
    callback(s, 409);
    verify(graph, never()).exchange(anyString(), anyString());
    assertThat(creators.findById(channel.getId()).orElseThrow().getMaster()).isNull();
  }

  @Test
  void cancelReadyPurgesProofAndCannotUndoCompletedOwnership() throws Exception {
    var s = ready(creator);
    String path = "/creators/portal/accounts/connect/meta/sessions/" + s.id();
    call(creator, post(path + "/cancel"), null, 200);
    assertThat(sessions.findById(s.id()).orElseThrow().getPayloadCiphertext()).isNull();
    call(creator, post(path + "/confirm"), Map.of("accountId", channel.getExternalId()), 409);
    channel = channel("INSTAGRAM");
    var completed = ready(creator);
    String completedPath = "/creators/portal/accounts/connect/meta/sessions/" + completed.id();
    call(creator, post(completedPath + "/confirm"), Map.of("accountId", channel.getExternalId()), 200);
    assertThat(call(creator, post(completedPath + "/cancel"), null, 200).path("data").path("status").asText())
        .isEqualTo("COMPLETED");
    assertThat(creators.findById(channel.getId()).orElseThrow().getMaster()).isNotNull();
  }

  @Test
  void cancellationDuringExchangePreventsReadyProof() throws Exception {
    var s = start(creator, Map.of("platform", "FACEBOOK"));
    when(graph.exchange(anyString(), anyString())).thenAnswer(i -> {
      try (var pool = Executors.newSingleThreadExecutor()) {
        pool.submit(() -> {
          call(creator, post("/creators/portal/accounts/connect/meta/sessions/" + s.id() + "/cancel"), null, 200);
          return null;
        }).get(15, TimeUnit.SECONDS);
      }
      return proof();
    });
    callback(s, 409);
    assertThat(sessions.findById(s.id()).orElseThrow().getPayloadCiphertext()).isNull();
    assertThat(creators.findById(channel.getId()).orElseThrow().getMaster()).isNull();
  }
  @MockBean MetaGraphClient graph;
  @MockBean Clock clock;
  @Autowired MetaOAuthSessionRepository sessions;
  @Autowired MetaSessionStore store;
  @Autowired com.influencermatch.backend.auth.service.AuthSessionStore loginSessions;
  @Autowired CreatorRepository creators;
  @Autowired CreatorMasterRepository masters;
  @Autowired CreatorInvitationRepository invitations;
  @Autowired CreatorAccountVerificationRepository verifications;
  User creator, other;
  Creator channel;
  Instant now;

  record Started(UUID id, String state, jakarta.servlet.http.Cookie cookie) {}

  @BeforeEach
  void setup() {
    now = MetaGraphClientTest.NOW;
    when(clock.instant()).thenAnswer(i -> now);
    when(clock.getZone()).thenReturn(ZoneOffset.UTC);
    creator = account(Role.CREATOR);
    other = account(Role.CREATOR);
    channel = channel("FACEBOOK");
    when(graph.exchange(anyString(), anyString()))
        .thenAnswer(
            i -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
              return proof();
            });
    when(graph.verify(anyString(), anyString()))
        .thenAnswer(
            i -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
              return proof();
            });
  }

  Creator channel(String platform) {
    return creators.saveAndFlush(
        Creator.builder()
            .platform(platform)
            .externalId(Long.toUnsignedString(UUID.randomUUID().getMostSignificantBits()))
            .userName("same-name")
            .sourceType(com.influencermatch.backend.creator.enums.CreatorSourceType.PUBLIC)
            .isStableId(true)
            .build());
  }

  MetaDtos.Proof proof() {
    return new MetaDtos.Proof(
        "meta-user-99",
        "private-user-token",
        now.plusSeconds(3600),
        Set.of("pages_show_list", "pages_read_engagement", "instagram_basic"),
        List.of(
            new MetaDtos.Asset(
                channel.getExternalId(),
                channel.getPlatform().equals("INSTAGRAM") ? "111" : channel.getExternalId(),
                "Meta Account",
                "same-name",
                Set.of("MANAGE"))));
  }

  Started start(User actor, Map<String, Object> body) throws Exception {
    var response =
        mvc.perform(
                post("/creators/portal/accounts/connect/meta/start")
                    .header("Authorization", "Bearer " + jwt.generateToken(actor))
                    .contentType("application/json")
                    .content(json.writeValueAsBytes(body)))
            .andReturn()
            .getResponse();
    assertThat(response.getStatus()).isEqualTo(200);
    var data = json.readTree(response.getContentAsString()).path("data");
    UUID id = UUID.fromString(data.path("sessionId").asText());
    URI url = URI.create(data.path("authorizationUrl").asText());
    String state =
        Arrays.stream(url.getRawQuery().split("&"))
            .filter(p -> p.startsWith("state="))
            .map(p -> URLDecoder.decode(p.substring(6), StandardCharsets.UTF_8))
            .findFirst()
            .orElseThrow();
    assertThat(url.getHost()).isEqualTo("www.facebook.com");
    assertThat(state).hasSize(64).doesNotContain(actor.getId().toString());
    assertThat(sessions.findById(id).orElseThrow().getStateHash()).isNotEqualTo(state);
    var header = response.getHeader("Set-Cookie");
    assertThat(header).contains("HttpOnly", "SameSite=Lax");
    var parsed = HttpCookie.parse(header).getFirst();
    var cookie = new jakarta.servlet.http.Cookie(parsed.getName(), parsed.getValue());
    assertThat(sessions.findById(id).orElseThrow().getBrowserBindingHash())
        .isNotEqualTo(cookie.getValue());
    return new Started(id, state, cookie);
  }

  Started ready(User actor) throws Exception {
    var started = start(actor, Map.of("platform", channel.getPlatform()));
    var response = callback(started, 200);
    assertThat(response.path("data").path("status").asText()).isEqualTo("READY");
    assertThat(response.toString())
        .doesNotContain("private-user-token", "same-name", "accounts", "scope");
    return started;
  }

  @Test
  void revokedLoginSessionCannotCompleteProviderCallback() throws Exception {
    var started = start(creator, Map.of("platform", "FACEBOOK"));
    UUID sid = sessions.findById(started.id()).orElseThrow().getAuthSessionId();
    loginSessions.revoke(sid);
    callback(started, 401);
    verify(graph, never()).exchange(anyString(), anyString());
    assertThat(creators.findById(channel.getId()).orElseThrow().getMaster()).isNull();
  }

  com.fasterxml.jackson.databind.JsonNode callback(Started s, int expected) throws Exception {
    return call(
        null,
        get("/integrations/meta/callback")
            .cookie(s.cookie())
            .param("state", s.state())
            .param("code", "single-code"),
        null,
        expected);
  }

  com.fasterxml.jackson.databind.JsonNode confirm(User actor, Started s, String id, int expected)
      throws Exception {
    return call(
        actor,
        post("/creators/portal/accounts/connect/meta/sessions/" + s.id() + "/confirm"),
        Map.of("accountId", id),
        expected);
  }

  String view(Started s) {
    return "/creators/portal/accounts/connect/meta/sessions/" + s.id();
  }

  void assertUnowned() {
    assertThat(creators.findById(channel.getId()).orElseThrow().getMaster()).isNull();
    assertThat(verifications.findByCreatorIdAndStatus(channel.getId(), "ACTIVE")).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"FACEBOOK", "INSTAGRAM"})
  void actualProofConfirmsOnlyExistingIdAndPurgesSensitivePayload(String platform)
      throws Exception {
    if (platform.equals("INSTAGRAM")) channel = channel(platform);
    var s = ready(creator);
    var stored = sessions.findById(s.id()).orElseThrow();
    assertThat(stored.getPayloadCiphertext()).doesNotContain("private-user-token", "same-name");
    var choices = call(creator, get(view(s)), null, 200).path("data");
    assertThat(choices.path("accounts").get(0).path("creatorId").asText())
        .isEqualTo(channel.getId().toString());
    assertThat(choices.toString())
        .doesNotContain("private-user-token", "tokenExpiresAt", "subject");
    assertUnowned();
    if (platform.equals("FACEBOOK")) {
      assertThat(choices.path("accounts").get(0).path("matchStatus").asText())
          .isEqualTo("AVAILABLE");
      var result = confirm(creator, s, channel.getExternalId(), 200).path("data");
      assertThat(result.path("status").asText()).isEqualTo("AUTHORIZED");
      assertThat(masters.findByUserId(creator.getId())).isPresent();
      return;
    }
    long before = creators.count();
    var result = confirm(creator, s, channel.getExternalId(), 200).path("data");
    assertThat(result.path("status").asText()).isEqualTo("AUTHORIZED");
    assertThat(creators.count()).isEqualTo(before);
    assertThat(masters.findByUserId(creator.getId())).isPresent();
    assertThat(sessions.findById(s.id()).orElseThrow().getPayloadCiphertext()).isNull();
    var verification = verifications.findByCreatorIdAndStatus(channel.getId(), "ACTIVE");
    assertThat(verification).hasSize(1);
    assertThat(verification.getFirst().getVerificationMethod()).isEqualTo("META_OAUTH");
    assertThat(verification.getFirst().getAccessTokenEncrypted()).isNull();
    assertThat(verification.getFirst().getRefreshTokenEncrypted()).isNull();
    var row =
        jdbc.queryForObject(
            "select raw_profile_data::text from creator_provider_identity where creator_id=?",
            String.class,
            channel.getId());
    assertThat(row).doesNotContain("private-user-token", "meta-user-99");
    assertThat(confirm(creator, s, channel.getExternalId(), 409).path("code").asText())
        .isEqualTo("META_OAUTH_ALREADY_PROCESSED");
    verify(graph, times(1)).verify(anyString(), eq(platform));
  }

  @Test
  void facebookMissingManageTaskIsInsufficientEvidenceAndCannotClaim() throws Exception {
    var base = proof();
    var noManage =
        new MetaDtos.Proof(
            base.subject(),
            base.token(),
            base.tokenExpiresAt(),
            base.scopes(),
            List.of(
                new MetaDtos.Asset(
                    channel.getExternalId(),
                    channel.getExternalId(),
                    "InfluenceMatch",
                    "same-name",
                    Set.of("CREATE_CONTENT", "ANALYZE"))));
    when(graph.exchange(anyString(), anyString())).thenReturn(noManage);
    when(graph.verify(anyString(), anyString())).thenReturn(noManage);

    var session = ready(creator);
    var choices = call(creator, get(view(session)), null, 200).path("data").path("accounts");
    assertThat(choices.get(0).path("matchStatus").asText())
        .isEqualTo("INSUFFICIENT_EVIDENCE");
    confirm(creator, session, channel.getExternalId(), 409);
    assertUnowned();
  }

  @ParameterizedTest
  @ValueSource(strings = {"FACEBOOK", "INSTAGRAM"})
  void createsCanonicalChannelInsteadOfLinkingAnotherRecordWithTheSameName(String platform)
      throws Exception {
    channel = channel(platform);
    var base = proof();
    String newId = Long.toUnsignedString(UUID.randomUUID().getMostSignificantBits());
    var mismatch =
        new MetaDtos.Proof(
            base.subject(),
            base.token(),
            base.tokenExpiresAt(),
            base.scopes(),
            List.of(
                new MetaDtos.Asset(
                    newId,
                    "FACEBOOK".equals(platform) ? newId : "111",
                    "InfluenceMatch",
                    null,
                    Set.of("MANAGE"))));
    when(graph.exchange(anyString(), anyString())).thenReturn(mismatch);
    when(graph.verify(anyString(), anyString())).thenReturn(mismatch);

    var session = ready(creator);
    var choices = call(creator, get(view(session)), null, 200).path("data").path("accounts");
    assertThat(choices.get(0).path("matchStatus").asText()).isEqualTo("CAN_CREATE");
    assertThat(creators.findByPlatformAndExternalId(platform, newId)).isEmpty();
    var connected = confirm(creator, session, newId, 200).path("data");
    var added = creators.findByPlatformAndExternalId(platform, newId).orElseThrow();
    assertThat(connected.path("creatorId").asText()).isEqualTo(added.getId().toString());
    assertThat(added.getDisplayName()).isEqualTo("InfluenceMatch");
    assertThat(added.getUserName()).isEqualTo(newId);
    assertThat(added.getIsStableId()).isTrue();
    assertThat(added.getSourceType().name()).isEqualTo("AUTHORIZED");
    assertThat(verifications.findByCreatorIdAndStatus(added.getId(), "ACTIVE"))
        .singleElement().satisfies(proof -> assertThat(proof.getVerificationMethod()).isEqualTo("META_OAUTH"));
    assertThat(call(creator, get("/creators/portal/accounts"), null, 200).path("data"))
        .anySatisfy(account -> {
          assertThat(account.path("id").asText()).isEqualTo(added.getId().toString());
          assertThat(account.path("verifiedByInfluencerMatch").asBoolean()).isTrue();
        });
    confirm(creator, session, newId, 409);
    assertUnowned();
  }

  @Test
  void blocksDuplicateCreationWhenFacebookPageAlreadyHasAnUnstableSlugRecord() throws Exception {
    String pageId = channel.getExternalId();
    String slug = "page." + UUID.randomUUID().toString().replace("-", "");
    channel.setExternalId(slug);
    channel.setUserName(slug);
    channel.setIsStableId(false);
    creators.saveAndFlush(channel);
    var base = proof();
    var authorizedPage = new MetaDtos.Proof(
        base.subject(), base.token(), base.tokenExpiresAt(), base.scopes(),
        List.of(new MetaDtos.Asset(pageId, pageId, "Page", slug.toUpperCase(Locale.ROOT), Set.of("MANAGE"))));
    when(graph.exchange(anyString(), anyString())).thenReturn(authorizedPage);
    when(graph.verify(anyString(), anyString())).thenReturn(authorizedPage);

    var session = ready(creator);
    var choice = call(creator, get(view(session)), null, 200).path("data").path("accounts").get(0);
    assertThat(choice.path("matchStatus").asText()).isEqualTo("INSUFFICIENT_EVIDENCE");
    assertThat(choice.path("matchReason").asText()).isEqualTo("UNSTABLE_CHANNEL_ID");
    assertThat(confirm(creator, session, pageId, 409).path("code").asText())
        .isEqualTo("META_ACCOUNT_NOT_MATCHED");
    assertThat(creators.findByPlatformAndExternalId("FACEBOOK", pageId)).isEmpty();
    assertUnowned();
  }

  @Test
  void limitsLinkingByPlatformAndInvalidatesPendingSessionsAfterUnlink() throws Exception {
    var first = channel;
    var initial = ready(creator);
    confirm(creator, initial, first.getExternalId(), 200);

    channel = channel("FACEBOOK");
    when(graph.exchange(anyString(), anyString())).thenReturn(proof());
    when(graph.verify(anyString(), anyString())).thenReturn(proof());
    var second = ready(creator);
    var choice = call(creator, get(view(second)), null, 200).path("data").path("accounts").get(0);
    assertThat(choice.path("matchReason").asText()).isEqualTo("CHANNEL_PLATFORM_ALREADY_LINKED");
    assertThat(confirm(creator, second, channel.getExternalId(), 409).path("code").asText())
        .isEqualTo("CHANNEL_PLATFORM_ALREADY_LINKED");

    String unlink = "/creators/portal/accounts/" + first.getId();
    call(other, org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(unlink), null, 404);
    var secondChannel = channel;
    channel = first;
    var liveInvitation = invite(creator.getEmail(), LocalDateTime.ofInstant(now, ZoneOffset.UTC).plusDays(1));
    assertThat(call(creator, org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(unlink),
        null, 409).path("code").asText()).isEqualTo("CHANNEL_UNLINK_BLOCKED");
    liveInvitation.setExpiresAt(LocalDateTime.ofInstant(now, ZoneOffset.UTC).minusDays(1));
    invitations.saveAndFlush(liveInvitation);
    channel = secondChannel;
    call(creator, org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(unlink), null, 204);
    assertThat(creators.findById(first.getId()).orElseThrow().getMaster()).isNull();
    assertThat(verifications.findByCreatorIdAndStatus(first.getId(), "REVOKED")).isNotEmpty();
    assertThat(call(creator, get(view(second)), null, 200).path("data").path("status").asText())
        .isEqualTo("EXPIRED");
    confirm(creator, ready(creator), channel.getExternalId(), 200);
  }

  @Test
  void concurrentFacebookConfirmationsForDifferentPagesOnlyLinkOne() throws Exception {
    var first = channel;
    var second = channel("FACEBOOK");
    var base = proof();
    var both = new MetaDtos.Proof(base.subject(), base.token(), base.tokenExpiresAt(), base.scopes(),
        List.of(base.assets().getFirst(), new MetaDtos.Asset(second.getExternalId(),
            second.getExternalId(), "Second page", null, Set.of("MANAGE"))));
    when(graph.exchange(anyString(), anyString())).thenReturn(both);
    when(graph.verify(anyString(), anyString())).thenReturn(both);
    var firstSession = ready(creator);
    var secondSession = ready(creator);
    var gate = new CountDownLatch(1);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var a = executor.submit(() -> confirmStatus(firstSession, first.getExternalId(), gate));
      var b = executor.submit(() -> confirmStatus(secondSession, second.getExternalId(), gate));
      gate.countDown();
      assertThat(List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(200, 409);
    }
    assertThat(creators.findChannelIdsByOwnerAndPlatform(creator.getId(), "FACEBOOK")).hasSize(1);
  }

  private int confirmStatus(Started session, String externalId, CountDownLatch gate) throws Exception {
    gate.await();
    return mvc.perform(post(view(session) + "/confirm")
        .header("Authorization", "Bearer " + jwt.generateToken(creator))
        .contentType("application/json")
        .content(json.writeValueAsBytes(Map.of("accountId", externalId))))
        .andReturn().getResponse().getStatus();
  }

  @Test
  void instagramCannotConfirmItsFacebookPageIdEvenIfThatIdExistsInTheDatabase() throws Exception {
    channel = channel("INSTAGRAM");
    var misleading = channel("INSTAGRAM");
    misleading.setExternalId("111");
    creators.saveAndFlush(misleading);
    var s = ready(creator);
    long before = creators.count();
    var response = confirm(creator, s, "111", 409);
    assertThat(response.path("code").asText()).isEqualTo("META_ACCOUNT_NOT_MATCHED");
    verify(graph, never()).verify(anyString(), anyString());
    assertUnowned();
    assertThat(creators.findById(misleading.getId()).orElseThrow().getMaster()).isNull();
    assertThat(creators.count()).isEqualTo(before);
    assertThat(masters.findByUserId(creator.getId())).isEmpty();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from creator_provider_identity where creator_id in (?,?)",
                Long.class,
                channel.getId(),
                misleading.getId()))
        .isZero();
    assertThat(sessions.findById(s.id()).orElseThrow().getStatus()).isEqualTo("READY");
  }

  @Test
  void instagramReusesFacebookMasterAndPreservesExistingFacebookEvidence() throws Exception {
    var facebook = channel;
    setOwner(creator);
    var facebookSession = ready(creator);
    UUID master =
        UUID.fromString(
            confirm(creator, facebookSession, facebook.getExternalId(), 200)
                .path("data")
                .path("masterId")
                .asText());
    String facebookBefore =
        jdbc.queryForObject(
            "select to_jsonb(c)::text from creator c where id=?", String.class, facebook.getId());
    String evidenceBefore =
        jdbc.queryForObject(
            "select to_jsonb(v)::text from creator_account_verification v where creator_id=?",
            String.class,
            facebook.getId());
    String identityBefore =
        jdbc.queryForObject(
            "select to_jsonb(i)::text from creator_provider_identity i where creator_id=?",
            String.class,
            facebook.getId());
    channel = channel("INSTAGRAM");
    var baseProof = proof();
    var granted = new HashSet<>(baseProof.scopes());
    granted.add("business_management");
    var instagramProof =
        new MetaDtos.Proof(
            baseProof.subject(),
            baseProof.token(),
            baseProof.tokenExpiresAt(),
            Set.copyOf(granted),
            List.of(
                new MetaDtos.Asset(
                    channel.getExternalId(),
                    facebook.getExternalId(),
                    "Instagram Creator",
                    "ig-test")));
    when(graph.exchange(anyString(), eq("INSTAGRAM")))
        .thenAnswer(
            i -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
              return instagramProof;
            });
    when(graph.verify(anyString(), eq("INSTAGRAM")))
        .thenAnswer(
            i -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
              return instagramProof;
            });
    var s = ready(creator);
    var result = confirm(creator, s, channel.getExternalId(), 200).path("data");
    assertThat(result.path("masterId").asText()).isEqualTo(master.toString());
    assertThat(creators.findById(channel.getId()).orElseThrow().getMaster().getId())
        .isEqualTo(master);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from creator_master where user_id=?", Long.class, creator.getId()))
        .isEqualTo(1L);
    assertThat(
            jdbc.queryForObject(
                "select to_jsonb(c)::text from creator c where id=?",
                String.class,
                facebook.getId()))
        .isEqualTo(facebookBefore);
    assertThat(
            jdbc.queryForObject(
                "select to_jsonb(v)::text from creator_account_verification v where creator_id=?",
                String.class,
                facebook.getId()))
        .isEqualTo(evidenceBefore);
    assertThat(
            jdbc.queryForObject(
                "select to_jsonb(i)::text from creator_provider_identity i where creator_id=?",
                String.class,
                facebook.getId()))
        .isEqualTo(identityBefore);
    var verification = verifications.findByCreatorIdAndStatus(channel.getId(), "ACTIVE");
    assertThat(verification).hasSize(1);
    assertThat(verification.getFirst().getGrantedScopes())
        .contains("business_management", "instagram_basic");
    assertThat(verification.getFirst().getAccessTokenEncrypted()).isNull();
    assertThat(verification.getFirst().getRefreshTokenEncrypted()).isNull();
    assertThat(
            jdbc.queryForObject(
                "select raw_profile_data->>'pageId' from creator_provider_identity where"
                    + " creator_id=? and provider='INSTAGRAM'",
                String.class,
                channel.getId()))
        .isEqualTo(facebook.getExternalId());
    assertThat(sessions.findById(s.id()).orElseThrow().getPayloadCiphertext()).isNull();
    assertThat(confirm(creator, s, channel.getExternalId(), 409).path("code").asText())
        .isEqualTo("META_OAUTH_ALREADY_PROCESSED");
    assertThat(verifications.findByCreatorIdAndStatus(channel.getId(), "ACTIVE")).hasSize(1);
  }

  @Test
  void onlySessionOwnerMayViewAndConfirmAndNonCreatorsCannotStart() throws Exception {
    var s = ready(creator);
    call(other, get(view(s)), null, 404);
    confirm(other, s, channel.getExternalId(), 404);
    call(null, get(view(s)), null, 401);
    confirm(null, s, channel.getExternalId(), 401);
    for (Role role : List.of(Role.BRAND, Role.ADMIN, Role.DATA_MANAGER))
      call(
          account(role),
          post("/creators/portal/accounts/connect/meta/start"),
          Map.of("platform", "FACEBOOK"),
          403);
    call(
        creator,
        post("/creators/portal/accounts/connect/meta/start"),
        Map.of("platform", "TIKTOK"),
        400);
    assertUnowned();
  }

  @Test
  void stateReplayAndExpiredSessionsNeverReuseAuthorizationCode() throws Exception {
    var s = ready(creator);
    callback(s, 409);
    verify(graph, times(1)).exchange(anyString(), anyString());
    call(
        null,
        get("/integrations/meta/callback").param("state", "bad").param("code", "code"),
        null,
        400);
    now = now.plusSeconds(600);
    assertThat(confirm(creator, s, channel.getExternalId(), 409).path("code").asText())
        .isEqualTo("META_OAUTH_SESSION_EXPIRED");
    assertThat(call(creator, get(view(s)), null, 200).path("data").path("status").asText())
        .isEqualTo("EXPIRED");
    store.expire();
    assertThat(sessions.findById(s.id()).orElseThrow().getPayloadCiphertext()).isNull();
    assertUnowned();
  }

  @Test
  void declinedOrFailedCallbackConsumesStateAndKeepsOwnershipUnchanged() throws Exception {
    var denied = start(creator, Map.of("platform", "FACEBOOK"));
    call(
        null,
        get("/integrations/meta/callback")
            .cookie(denied.cookie())
            .param("state", denied.state())
            .param("error", "access_denied"),
        null,
        403);
    assertThat(sessions.findById(denied.id()).orElseThrow().getStatus()).isEqualTo("FAILED");
    callback(denied, 409);
    var failed = start(creator, Map.of("platform", "FACEBOOK"));
    when(graph.exchange(anyString(), anyString()))
        .thenThrow(new BusinessException(ErrorCode.META_PROVIDER_ERROR, "Provider unavailable"));
    callback(failed, 502);
    assertThat(sessions.findById(failed.id()).orElseThrow().getPayloadCiphertext()).isNull();
    callback(failed, 409);
    assertUnowned();
  }

  @ParameterizedTest
  @ValueSource(strings = {"unstable", "not-listed", "invalid-id", "missing-manage"})
  void rejectsCreationOrLinkingWithoutEligibleProof(String reason) throws Exception {
    if (reason.equals("invalid-id")) {
      channel.setExternalId("unstable-" + channel.getExternalId());
      creators.saveAndFlush(channel);
    }
    var s = ready(creator);
    long count = creators.count();
    var original = channel.getExternalId();
    if (reason.equals("unstable")) {
      channel.setIsStableId(false);
      creators.saveAndFlush(channel);
    }
    if (reason.equals("invalid-id") || reason.equals("missing-manage")) {
      channel.setExternalId("old-" + original);
      creators.saveAndFlush(channel);
      when(graph.verify(anyString(), anyString()))
          .thenReturn(
              new MetaDtos.Proof(
                  "meta-user-99",
                  "private-user-token",
                  now.plusSeconds(3600),
                  proof().scopes(),
                  List.of(new MetaDtos.Asset(original, original, "Meta", "same-name",
                      reason.equals("invalid-id") ? Set.of("MANAGE") : Set.of("ANALYZE")))));
    }
    confirm(creator, s, reason.equals("not-listed") ? "not-granted-id" : original, 409);
    assertThat(creators.count()).isEqualTo(count);
    assertUnowned();
    assertThat(masters.findByUserId(creator.getId())).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"authVersion", "disabled", "unverified", "permission", "role"})
  void stateChangesDuringProviderVerificationAreRecheckedBeforeCommit(String change)
      throws Exception {
    var s = ready(creator);
    when(graph.verify(anyString(), anyString()))
        .thenAnswer(
            i -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
              switch (change) {
                case "authVersion" ->
                    jdbc.update(
                        "update \"user\" set auth_version=auth_version+1 where id=?",
                        creator.getId());
                case "disabled" ->
                    jdbc.update(
                        "update \"user\" set status='DISABLED' where id=?", creator.getId());
                case "unverified" ->
                    jdbc.update(
                        "update \"user\" set email_verified=false where id=?", creator.getId());
                case "role" ->
                    jdbc.update("update \"user\" set role='BRAND' where id=?", creator.getId());
                case "permission" ->
                    jdbc.update(
                        "insert into role_permission_override(id,role,permission,enabled)"
                            + " values(?,'CREATOR','CLAIM_CREATOR_PROFILE',false)",
                        UUID.randomUUID());
              }
              return proof();
            });
    try {
      confirm(creator, s, channel.getExternalId(), 403);
      assertUnowned();
    } finally {
      if (change.equals("permission"))
        jdbc.update(
            "delete from role_permission_override where role='CREATOR' and"
                + " permission='CLAIM_CREATOR_PROFILE'");
    }
  }

  CreatorInvitation invite(String email, LocalDateTime expiry) {
    var brand = account(Role.BRAND);
    return invitations.saveAndFlush(
        CreatorInvitation.builder()
            .targetCreator(channel)
            .invitedBy(brand)
            .invitedEmail(email)
            .tokenHash(UUID.randomUUID().toString().replace("-", "").repeat(2))
            .status("PENDING")
            .expiresAt(expiry)
            .build());
  }

  @Test
  void revokingManualEvidenceKeepsOwnershipAfterSameCreatorVerifiesWithMeta() throws Exception {
    var manager = account(Role.DATA_MANAGER);
    String claimId = call(
            creator,
            post("/creators/" + channel.getId() + "/claim"),
            Map.of("evidenceUrls", List.of("https://proof.test/manual"), "note", "Manual verification"),
            201)
        .at("/data/id").asText();
    call(manager, patch("/data/creator-claims/" + claimId + "/review"),
        Map.of("decision", "APPROVED", "reason", "Verified manual evidence", "reviewEvidenceType", "ACCOUNT_SETTINGS", "reviewVerificationNote", "Checked account settings"), 200);
    UUID manualMaster = masters.findByUserId(creator.getId()).orElseThrow().getId();

    var session = ready(creator);
    var connected = confirm(creator, session, channel.getExternalId(), 200).path("data");
    assertThat(connected.path("masterId").asText()).isEqualTo(manualMaster.toString());
    var revoked = call(manager, post("/data/creator-claims/" + claimId + "/revoke"),
        Map.of("reason", "Manual evidence was withdrawn"), 200).path("data");
    assertThat(revoked.path("status").asText()).isEqualTo("REVOKED");
    assertThat(jdbc.queryForObject(
        "select master_id from creator where id=?", UUID.class, channel.getId())).isEqualTo(manualMaster);
  }

  @Test
  void manualReviewAndMetaConfirmationCannotAssignDifferentOwners() throws Exception {
    channel = channel("INSTAGRAM");
    var s = ready(creator);
    var manager = account(Role.DATA_MANAGER);
    var claimId =
        call(
                other,
                post("/creators/" + channel.getId() + "/claim"),
                Map.of(
                    "evidenceUrls",
                    List.of("https://proof.test/manual"),
                    "note",
                    "Manual fallback"),
                201)
            .at("/data/id")
            .asText();
    var creatorToken = jwt.generateToken(creator);
    var managerToken = jwt.generateToken(manager);
    var begin = new CountDownLatch(1);
    var waiting = new CountDownLatch(2);
    var pool = Executors.newFixedThreadPool(2);
    try {
      var oauth =
          pool.submit(
              () -> {
                waiting.countDown();
                assertThat(begin.await(10, TimeUnit.SECONDS)).isTrue();
                return mvc.perform(
                        post("/creators/portal/accounts/connect/meta/sessions/"
                                + s.id()
                                + "/confirm")
                            .header("Authorization", "Bearer " + creatorToken)
                            .contentType("application/json")
                            .content(
                                json.writeValueAsBytes(
                                    Map.of("accountId", channel.getExternalId()))))
                    .andReturn()
                    .getResponse()
                    .getStatus();
              });
      var manual =
          pool.submit(
              () -> {
                waiting.countDown();
                assertThat(begin.await(10, TimeUnit.SECONDS)).isTrue();
                return mvc.perform(
                        patch("/data/creator-claims/" + claimId + "/review")
                            .header("Authorization", "Bearer " + managerToken)
                            .contentType("application/json")
                            .content("{\"decision\":\"APPROVED\",\"reason\":\"Reviewed proof\",\"reviewEvidenceType\":\"ACCOUNT_SETTINGS\",\"reviewVerificationNote\":\"Checked account settings\"}"))
                    .andReturn()
                    .getResponse()
                    .getStatus();
              });
      assertThat(waiting.await(10, TimeUnit.SECONDS)).isTrue();
      begin.countDown();
      assertThat(List.of(oauth.get(20, TimeUnit.SECONDS), manual.get(20, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(200, 409);
    } finally {
      pool.shutdownNow();
    }
    assertThat(
            jdbc.queryForObject(
                "select count(*) from creator_master where user_id in (?,?)",
                Long.class,
                creator.getId(),
                other.getId()))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from audit_log where"
                    + " action='REJECT_CREATOR_INVITATION_OR_OWNERSHIP' and entity_id=?",
                Long.class,
                channel.getId()))
        .isEqualTo(1);
  }

  @Test
  void generalConnectCannotBypassAnInvitationToAnotherEmail() throws Exception {
    var s = ready(creator);
    var invitation =
        invite(other.getEmail(), LocalDateTime.ofInstant(now.plusSeconds(3600), ZoneOffset.UTC));
    confirm(creator, s, channel.getExternalId(), 403);
    assertUnowned();
    assertThat(invitations.findById(invitation.getId()).orElseThrow().getStatus())
        .isEqualTo("PENDING");
  }

  @Test
  void explicitInvitationIsBoundToTargetEmailAndConsumedWithOwnership() throws Exception {
    channel = channel("INSTAGRAM");
    String token = UUID.randomUUID().toString();
    var invitation =
        invite(creator.getEmail(), LocalDateTime.ofInstant(now.plusSeconds(3600), ZoneOffset.UTC));
    invitation.setTokenHash(
        com.influencermatch.backend.creator.service.CreatorInvitationService.hashToken(token));
    invitations.saveAndFlush(invitation);
    call(
        other,
        post("/creators/portal/accounts/connect/meta/start"),
        Map.of("platform", channel.getPlatform(), "invitationToken", token),
        403);
    var s = start(creator, Map.of("platform", channel.getPlatform(), "invitationToken", token));
    callback(s, 200);
    confirm(creator, s, channel.getExternalId(), 200);
    assertThat(invitations.findById(invitation.getId()).orElseThrow().getStatus())
        .isEqualTo("ACCEPTED");
  }

  @ParameterizedTest
  @ValueSource(strings = {"expired", "used"})
  void explicitInvitationIsRecheckedAfterOAuth(String change) throws Exception {
    String token = UUID.randomUUID().toString();
    var invitation =
        invite(creator.getEmail(), LocalDateTime.ofInstant(now.plusSeconds(3600), ZoneOffset.UTC));
    invitation.setTokenHash(
        com.influencermatch.backend.creator.service.CreatorInvitationService.hashToken(token));
    invitations.saveAndFlush(invitation);
    var s = start(creator, Map.of("platform", "FACEBOOK", "invitationToken", token));
    callback(s, 200);
    if (change.equals("used")) invitation.setStatus("ACCEPTED");
    else invitation.setExpiresAt(LocalDateTime.ofInstant(now, ZoneOffset.UTC));
    invitations.saveAndFlush(invitation);
    confirm(creator, s, channel.getExternalId(), 409);
    assertUnowned();
  }

  @Test
  void invitationCannotCreateAnotherGrantedPage() throws Exception {
    String token = UUID.randomUUID().toString();
    var invitation =
        invite(creator.getEmail(), LocalDateTime.ofInstant(now.plusSeconds(3600), ZoneOffset.UTC));
    invitation.setTokenHash(
        com.influencermatch.backend.creator.service.CreatorInvitationService.hashToken(token));
    invitations.saveAndFlush(invitation);
    String otherPage = Long.toUnsignedString(UUID.randomUUID().getMostSignificantBits());
    var base = proof();
    var wrongPage = new MetaDtos.Proof(base.subject(), base.token(), base.tokenExpiresAt(), base.scopes(),
        List.of(new MetaDtos.Asset(otherPage, otherPage, "Other Page", null, Set.of("MANAGE"))));
    when(graph.exchange(anyString(), anyString())).thenReturn(wrongPage);
    when(graph.verify(anyString(), anyString())).thenReturn(wrongPage);
    var s = start(creator, Map.of("platform", "FACEBOOK", "invitationToken", token));
    callback(s, 200);
    var choice = call(creator, get(view(s)), null, 200).path("data").path("accounts").get(0);
    assertThat(choice.path("matchStatus").asText()).isEqualTo("UNAVAILABLE");
    assertThat(choice.path("matchReason").asText()).isEqualTo("TARGET_MISMATCH");
    confirm(creator, s, otherPage, 409);
    assertThat(creators.findByPlatformAndExternalId("FACEBOOK", otherPage)).isEmpty();
    assertThat(invitations.findById(invitation.getId()).orElseThrow().getStatus()).isEqualTo("PENDING");
    assertUnowned();
  }

  void setOwner(User user) {
    var master =
        masters.saveAndFlush(
            CreatorMaster.builder().user(user).canonicalName("Owner").status("ACTIVE").build());
    channel.setMaster(master);
    channel.setSourceType(com.influencermatch.backend.creator.enums.CreatorSourceType.AUTHORIZED);
    channel.setAuthorizedAt(LocalDateTime.ofInstant(now, ZoneOffset.UTC));
    creators.saveAndFlush(channel);
  }

  @ParameterizedTest
  @ValueSource(strings = {"FACEBOOK", "INSTAGRAM"})
  void ownershipAppearingDuringProviderCallReturns409WithDurableAudit(String platform)
      throws Exception {
    if (platform.equals("INSTAGRAM")) channel = channel(platform);
    var s = ready(creator);
    when(graph.verify(anyString(), anyString()))
        .thenAnswer(
            i -> {
              setOwner(other);
              return proof();
            });
    confirm(creator, s, channel.getExternalId(), 409);
    assertThat(
            jdbc.queryForObject(
                "select m.user_id from creator c join creator_master m on m.id=c.master_id where"
                    + " c.id=?",
                UUID.class,
                channel.getId()))
        .isEqualTo(other.getId());
    assertThat(
            jdbc.queryForObject(
                "select count(*) from audit_log where entity_id=? and"
                    + " action='REJECT_CREATOR_INVITATION_OR_OWNERSHIP'",
                Long.class,
                channel.getId()))
        .isEqualTo(1);
    assertThat(masters.findByUserId(creator.getId())).isEmpty();
    assertThat(sessions.findById(s.id()).orElseThrow().getStatus()).isEqualTo("READY");
  }

  @Test
  void concurrentConfirmOnOneSessionHasOneWinnerAndNoDuplicateEvidence() throws Exception {
    channel = channel("INSTAGRAM");
    var s = ready(creator);
    String externalId = channel.getExternalId();
    var freshProof = proof();
    channel.setExternalId("old-" + externalId);
    creators.saveAndFlush(channel);
    when(graph.verify(anyString(), anyString())).thenReturn(freshProof);
    var ready = new CountDownLatch(2);
    var gate = new CountDownLatch(1);
    try (var pool = Executors.newFixedThreadPool(2)) {
      Callable<Integer> request =
          () -> {
            ready.countDown();
            assertThat(gate.await(10, TimeUnit.SECONDS)).isTrue();
            return mvc.perform(
                    post(view(s) + "/confirm")
                        .header("Authorization", "Bearer " + jwt.generateToken(creator))
                        .contentType("application/json")
                        .content(
                            json.writeValueAsBytes(Map.of("accountId", externalId))))
                .andReturn()
                .getResponse()
                .getStatus();
          };
      var a = pool.submit(request);
      var b = pool.submit(request);
      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      gate.countDown();
      assertThat(List.of(a.get(20, TimeUnit.SECONDS), b.get(20, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(200, 409);
    }
    UUID addedId = creators.findByPlatformAndExternalId("INSTAGRAM", externalId).orElseThrow().getId();
    assertThat(verifications.findByCreatorIdAndStatus(addedId, "ACTIVE")).hasSize(1);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from creator_identity_audit where account_id=? and"
                    + " event_type='LINK_META_ACCOUNT'",
                Long.class,
                addedId))
        .isEqualTo(1);
  }

  @Test
  void secondSessionForSameOwnerUpdatesEvidenceInsteadOfCreatingDuplicateRows() throws Exception {
    channel = channel("INSTAGRAM");
    var first = ready(creator);
    confirm(creator, first, channel.getExternalId(), 200);
    var second = ready(creator);
    confirm(creator, second, channel.getExternalId(), 200);
    assertThat(verifications.findByCreatorIdAndStatus(channel.getId(), "ACTIVE")).hasSize(1);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from creator_provider_identity where creator_id=?",
                Long.class,
                channel.getId()))
        .isEqualTo(1);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void auditFailureRollsBackMasterOwnershipEvidenceAndSessionConsumption(boolean create)
      throws Exception {
    channel = channel("INSTAGRAM");
    String externalId = channel.getExternalId();
    var freshProof = proof();
    var s = ready(creator);
    if (create) {
      channel.setExternalId("old-" + externalId);
      creators.saveAndFlush(channel);
      when(graph.verify(anyString(), anyString())).thenReturn(freshProof);
    }
    String suffix = UUID.randomUUID().toString().replace("-", "");
    String fn = "meta_fail_" + suffix, tr = "meta_fail_tr_" + suffix;
    jdbc.execute(
        "create function "
            + fn
            + "() returns trigger language plpgsql as $$ begin if exists "
            + "(select 1 from creator where id=new.account_id and platform='INSTAGRAM' and external_id='"
            + externalId
            + "') then raise exception 'Audit failed'; end if; return new; end $$");
    jdbc.execute(
        "create trigger "
            + tr
            + " before insert on creator_identity_audit for each row execute function "
            + fn
            + "()");
    try {
      confirm(creator, s, externalId, 500);
      assertUnowned();
      if (create) assertThat(creators.findByPlatformAndExternalId("INSTAGRAM", externalId)).isEmpty();
      assertThat(masters.findByUserId(creator.getId())).isEmpty();
      assertThat(sessions.findById(s.id()).orElseThrow().getStatus()).isEqualTo("READY");
      assertThat(sessions.findById(s.id()).orElseThrow().getPayloadCiphertext()).isNotNull();
    } finally {
      jdbc.execute("drop trigger " + tr + " on creator_identity_audit");
      jdbc.execute("drop function " + fn + "()");
    }
    confirm(creator, s, externalId, 200);
  }

  @ParameterizedTest
  @ValueSource(strings = {"facebook", "instagram"})
  void oldMockRoutesCannotVerifyMetaEvenWithMockClientEnabled(String platform) throws Exception {
    call(creator, post("/creators/portal/accounts/connect/" + platform + "/start"), Map.of(), 503);
    call(
        creator,
        post("/creators/claim/oauth/" + platform + "/callback"),
        Map.of("token", "fake", "code", "sim:any:any"),
        503);
    var master =
        masters.saveAndFlush(
            CreatorMaster.builder()
                .user(creator)
                .canonicalName("Creator")
                .status("ACTIVE")
                .build());
    call(
        creator,
        post("/creators/portal/accounts/connect/" + platform + "/callback"),
        Map.of("code", "sim:any:any"),
        503);
    assertThat(master.getId()).isNotNull();
    assertUnowned();
    verifyNoInteractions(graph);
  }

  @Test
  void callbackRequiresTheOriginalBrowserAndCannotUseAForwardedAuthorizationUrl() throws Exception {
    var s = start(creator, Map.of("platform", "FACEBOOK"));
    call(
        null,
        get("/integrations/meta/callback").param("state", s.state()).param("code", "code"),
        null,
        403);
    call(
        null,
        get("/integrations/meta/callback")
            .cookie(new jakarta.servlet.http.Cookie(s.cookie().getName(), "0".repeat(64)))
            .param("state", s.state())
            .param("code", "code"),
        null,
        403);
    assertThat(sessions.findById(s.id()).orElseThrow().getStatus()).isEqualTo("NEW");
    verifyNoInteractions(graph);
    callback(s, 200);
  }

  @Test
  void simultaneousCallbacksExchangeCodeOnceAndDoNotHoldLocksDuringHttp() throws Exception {
    var s = start(creator, Map.of("platform", "FACEBOOK"));
    var fetching = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    when(graph.exchange(anyString(), anyString()))
        .thenAnswer(
            i -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
              fetching.countDown();
              assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
              return proof();
            });
    try (var pool = Executors.newFixedThreadPool(2)) {
      var a = pool.submit(() -> callback(s, 200));
      assertThat(fetching.await(10, TimeUnit.SECONDS)).isTrue();
      try {
        callback(s, 409);
      } finally {
        release.countDown();
      }
      a.get(10, TimeUnit.SECONDS);
    }
    verify(graph, times(1)).exchange(anyString(), anyString());
    assertUnowned();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void twoDifferentCreatorsCompetingForOneChannelHaveOneOwner(boolean create) throws Exception {
    channel = channel("INSTAGRAM");
    var a = ready(creator);
    var b = ready(other);
    String externalId = channel.getExternalId();
    if (create) {
      var freshProof = proof();
      channel.setExternalId("old-" + externalId);
      creators.saveAndFlush(channel);
      when(graph.verify(anyString(), anyString())).thenReturn(freshProof);
    }
    var ready = new CountDownLatch(2);
    var gate = new CountDownLatch(1);
    try (var pool = Executors.newFixedThreadPool(2)) {
      var futures = new ArrayList<Future<Integer>>();
      int index = 0;
      for (User user : List.of(creator, other)) {
        var session = index++ == 0 ? a : b;
        futures.add(
            pool.submit(
                () -> {
                  ready.countDown();
                  assertThat(gate.await(10, TimeUnit.SECONDS)).isTrue();
                  return mvc.perform(
                          post(view(session) + "/confirm")
                              .header("Authorization", "Bearer " + jwt.generateToken(user))
                              .contentType("application/json")
                              .content(
                                  json.writeValueAsBytes(
                                      Map.of("accountId", externalId))))
                      .andReturn()
                      .getResponse()
                      .getStatus();
                }));
      }
      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      gate.countDown();
      assertThat(
              List.of(
                  futures.get(0).get(20, TimeUnit.SECONDS),
                  futures.get(1).get(20, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(200, 409);
    }
    UUID linkedId = creators.findByPlatformAndExternalId("INSTAGRAM", externalId).orElseThrow().getId();
    assertThat(verifications.findByCreatorIdAndStatus(linkedId, "ACTIVE")).hasSize(1);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from creator_master where user_id in (?,?)",
                Long.class,
                creator.getId(),
                other.getId()))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from audit_log where entity_id=? and"
                    + " action='REJECT_CREATOR_INVITATION_OR_OWNERSHIP'",
                Long.class,
                linkedId))
        .isEqualTo(1);
  }

  @Test
  void twoDifferentChannelsConfirmedConcurrentlyReuseOneMaster() throws Exception {
    channel = channel("INSTAGRAM");
    var second = channel("INSTAGRAM");
    var all =
        new MetaDtos.Proof(
            "meta-user-99",
            "private-user-token",
            now.plusSeconds(3600),
            proof().scopes(),
            List.of(
                proof().assets().getFirst(),
                new MetaDtos.Asset(
                    second.getExternalId(), second.getExternalId(), "Second", "second")));
    when(graph.exchange(anyString(), anyString())).thenReturn(all);
    when(graph.verify(anyString(), anyString())).thenReturn(all);
    var a = ready(creator);
    var b = ready(creator);
    var gate = new CountDownLatch(1);
    var ready = new CountDownLatch(2);
    try (var pool = Executors.newFixedThreadPool(2)) {
      var futures = new ArrayList<Future<Integer>>();
      int index = 0;
      for (var account : List.of(channel, second)) {
        var s = index++ == 0 ? a : b;
        futures.add(
            pool.submit(
                () -> {
                  ready.countDown();
                  assertThat(gate.await(10, TimeUnit.SECONDS)).isTrue();
                  return mvc.perform(
                          post(view(s) + "/confirm")
                              .header("Authorization", "Bearer " + jwt.generateToken(creator))
                              .contentType("application/json")
                              .content(
                                  json.writeValueAsBytes(
                                      Map.of("accountId", account.getExternalId()))))
                      .andReturn()
                      .getResponse()
                      .getStatus();
                }));
      }
      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      gate.countDown();
      assertThat(
              List.of(
                  futures.get(0).get(20, TimeUnit.SECONDS),
                  futures.get(1).get(20, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(200, 409);
    }
    var master = masters.findByUserId(creator.getId()).orElseThrow();
    assertThat(List.of(channel, second))
        .anySatisfy(
            c ->
                assertThat(
                        jdbc.queryForObject(
                            "select master_id from creator where id=?", UUID.class, c.getId()))
                    .isEqualTo(master.getId()));
  }

  @Test
  void providerRevocationPurgesProofAndShortTokenLifeBoundsSessionExpiry() throws Exception {
    var shortProof =
        new MetaDtos.Proof(
            proof().subject(),
            proof().token(),
            now.plusSeconds(60),
            proof().scopes(),
            proof().assets());
    when(graph.exchange(anyString(), anyString())).thenReturn(shortProof);
    var s = ready(creator);
    assertThat(sessions.findById(s.id()).orElseThrow().getExpiresAt())
        .isEqualTo(now.plusSeconds(60));
    when(graph.verify(anyString(), anyString()))
        .thenThrow(new BusinessException(ErrorCode.META_AUTHORIZATION_REJECTED, "Access revoked"));
    confirm(creator, s, channel.getExternalId(), 403);
    assertThat(sessions.findById(s.id()).orElseThrow().getPayloadCiphertext()).isNull();
    assertUnowned();
  }

  @Test
  void v16UpgradePreservesExistingAccountOwnershipAndDoesNotInventSessions() {
    String schema = "meta_upgrade_" + UUID.randomUUID().toString().replace("-", "");
    try {
      var old =
          org.flywaydb.core.Flyway.configure()
              .dataSource(jdbc.getDataSource())
              .schemas(schema)
              .defaultSchema(schema)
              .target("16")
              .load();
      old.migrate();
      UUID u = UUID.randomUUID(), c = UUID.randomUUID(), m = UUID.randomUUID();
      jdbc.update(
          "insert into "
              + schema
              + ".\"user\"(id,email,full_name,role,status,email_verified,created_at,updated_at)"
              + " values(?,'keep@example.test','Keep','CREATOR','ACTIVE',true,now(),now())",
          u);
      jdbc.update(
          "insert into "
              + schema
              + ".creator_master(id,user_id,canonical_name,status,created_at,updated_at)"
              + " values(?,?,'Keep','ACTIVE',now(),now())",
          m,
          u);
      jdbc.update(
          "insert into "
              + schema
              + ".creator(id,platform,external_id,user_name,master_id,source_type,authorized_at,created_at,updated_at)"
              + " values(?,'FACEBOOK','111','Keep',?,'AUTHORIZED',now(),now(),now())",
          c,
          m);
      var before =
          jdbc.queryForObject(
              "select to_jsonb(c)::text from " + schema + ".creator c where id=?", String.class, c);
      assertThat(
              org.flywaydb.core.Flyway.configure()
                  .dataSource(jdbc.getDataSource())
                  .schemas(schema)
                  .defaultSchema(schema)
                  .target("20")
                  .load()
                  .migrate()
                  .migrationsExecuted)
          .isEqualTo(4);
      assertThat(
              jdbc.queryForObject(
                  "select to_jsonb(c)::text from " + schema + ".creator c where id=?",
                  String.class,
                  c))
          .isEqualTo(before);
      assertThat(
              jdbc.queryForObject(
                  "select count(*) from " + schema + ".meta_oauth_session", Long.class))
          .isZero();
      assertThat(
              jdbc.queryForObject(
                  "select count(*) from " + schema + ".\"user\" where id=? and email_verified=true",
                  Long.class,
                  u))
          .isEqualTo(1);
    } finally {
      jdbc.execute("drop schema if exists " + schema + " cascade");
    }
  }
}
