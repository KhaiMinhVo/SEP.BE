package com.influencermatch.backend.creator.tiktok;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.influencermatch.backend.creator.client.provider.TikTokSandboxProofProvider.Authorization;
import com.influencermatch.backend.creator.client.provider.TikTokSandboxProofProvider.VerifiedAccount;
import com.influencermatch.backend.creator.enums.CreatorSourceType;
import com.influencermatch.backend.creator.model.CreatorMaster;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = {
    "application.tiktok.enabled=false",
    "application.channel-oauth.tiktok-sandbox-enabled=false",
    "application.channel-metrics.tiktok=true",
    "application.channel-metrics.crawler-enabled=true",
    "application.channel-metrics.worker-enabled=false",
    "application.tiktok-oauth.mode=PRODUCTION",
    "application.tiktok-oauth.production.enabled=true",
    "application.tiktok-oauth.production.client-key=production-key",
    "application.tiktok-oauth.production.client-secret=production-test-secret",
    "application.tiktok-oauth.production.redirect-uri=https://prod.example/api/v1/integrations/tiktok/callback",
    "application.tiktok-oauth.production.scope=user.info.basic,user.info.profile"
})
class TikTokProductionOAuthPostgresIntegrationTest extends TikTokTestSupport {
  @Test
  void productionRelinksExistingSandboxChannelWithoutChangingItsIdentity() throws Exception {
    var master = masters.saveAndFlush(CreatorMaster.builder().user(actor)
        .canonicalName("Existing creator").status("ACTIVE").build());
    channel.setMaster(master);
    channel.setSourceType(CreatorSourceType.AUTHORIZED);
    channel.setAuthorizedAt(LocalDateTime.ofInstant(now, ZoneOffset.UTC));
    creators.saveAndFlush(channel);
    jdbc.update("""
        insert into creator_account_verification
          (creator_id, verified_by_user_id, verification_method, verified_at)
        values (?, ?, 'TIKTOK_OAUTH_SANDBOX', ?)
        """, channel.getId(), actor.getId(), LocalDateTime.ofInstant(now, ZoneOffset.UTC));
    jdbc.update("""
        insert into tiktok_account_binding
          (id, environment, client_key, open_id, creator_id, username, verified_at, created_at, updated_at)
        values (?, 'SANDBOX', 'sandbox-key', ?, ?, 'crawler_name', now(), now(), now())
        """, UUID.randomUUID(), providerAccountId, channel.getId());
    when(provider.authorize(eq("real-code"), any(TikTokLoginProperties.class)))
        .thenReturn(new Authorization(
            new VerifiedAccount(providerAccountId, "real_username", "Real name"), "temporary-token",
            Set.of("user.info.basic", "user.info.profile")));

    var options = call(actor, get("/creators/portal/accounts/connection-options"), null, 200).path("data");
    assertThat(options.findValuesAsText("environment")).contains("PRODUCTION").doesNotContain("SANDBOX");
    var session = start(Map.of());
    assertThat(row(session.id())).contains("production-key", "PRODUCTION");

    var result = callback(session, 200).path("data");
    assertThat(result.path("creatorId").asText()).isEqualTo(channel.getId().toString());
    assertThat(result.path("masterId").asText()).isEqualTo(master.getId().toString());
    verify(provider).authorize(eq("real-code"), argThat(config -> "production-key".equals(config.clientKey())));
    verify(provider, never()).verify(anyString());
    assertThat(jdbc.queryForList("""
        select environment from tiktok_account_binding where creator_id=?
        """, String.class, channel.getId())).containsExactlyInAnyOrder("SANDBOX", "PRODUCTION");
    assertThat(jdbc.queryForObject("""
        select verification_status from creator_identity_catalog_state where creator_id=?
        """, String.class, channel.getId())).isEqualTo("VERIFIED");
    var linked = call(actor, get("/creators/portal/accounts"), null, 200).path("data");
    assertThat(linked.findValuesAsText("method")).contains("TIKTOK_OAUTH_PRODUCTION");
    var metrics = call(actor, get("/creators/portal/accounts/metrics"), null, 200).path("data").get(0);
    assertThat(metrics.path("syncAvailable").asBoolean()).isTrue();
    assertThat(metrics.path("syncStatus").asText()).isEqualTo("PENDING");
    assertThat(jdbc.queryForObject("""
        select credential is null and next_run is not null
        from creator_channel_metric_grant where creator_id=?
        """, Boolean.class, channel.getId())).isTrue();
    callback(session, 409);
    call(actor, delete("/creators/portal/accounts/" + channel.getId()), null, 204);
  }
  @Test
  void rejectsCallbackFromDifferentEnvironmentBeforeExchangingCode() throws Exception {
    var session = start(Map.of());
    jdbc.update("update tiktok_oauth_session set environment='SANDBOX' where id=?", session.id());

    callback(session, 503);

    verify(provider, never()).authorize(anyString(), any(TikTokLoginProperties.class));
    verify(provider, never()).verify(anyString());
    assertThat(row(session.id())).contains("FAILED");
  }

}
