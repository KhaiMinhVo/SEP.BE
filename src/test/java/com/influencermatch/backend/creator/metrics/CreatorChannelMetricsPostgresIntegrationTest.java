package com.influencermatch.backend.creator.metrics;

import static com.influencermatch.backend.creator.metrics.ChannelMetricResult.Status.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.influencermatch.backend.creator.meta.*;
import com.influencermatch.backend.support.PostgresApiTestSupport;
import com.influencermatch.backend.user.enums.Role;
import com.influencermatch.backend.user.model.User;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = {
    "application.channel-metrics.worker-enabled=false",
    "application.channel-metrics.encryption-key=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="
})
class CreatorChannelMetricsPostgresIntegrationTest extends PostgresApiTestSupport {
  private static final String PORTAL = "/creators/portal/accounts";
  @MockBean ChannelMetricProviders providers;
  @Autowired ScheduledChannelMetrics scheduler;
  @Autowired MetricGrantCipher cipher;
  private User owner;
  private User other;
  private UUID channel;
  private UUID master;
  private String externalId;
  private MetricGrant original;

  @BeforeEach
  void fixtures() {
    owner = account(Role.CREATOR);
    other = account(Role.CREATOR);
    channel = UUID.randomUUID();
    externalId = Long.toUnsignedString(channel.getMostSignificantBits());
    master = UUID.randomUUID();
    original = new MetricGrant("FACEBOOK", externalId, "short-grant-secret", null, Set.of(),
        Instant.now().plusSeconds(3600), null, true, true);
    jdbc.update("""
        insert into creator_master(id,user_id,canonical_name,status,created_at,updated_at)
        values (?,?,'Owner','ACTIVE',now(),now())
        """, master, owner.getId());
    jdbc.update("""
        insert into creator(id,platform,external_id,user_name,source_type,master_id,authorized_at,
                           is_stable_id,created_at,updated_at)
        values (?,'FACEBOOK',?,'page','AUTHORIZED',?,now(),true,now(),now())
        """, channel, externalId, master);
    when(providers.enabled("FACEBOOK")).thenReturn(true);
    when(providers.metaGrant(eq("FACEBOOK"), eq(OAuthFlow.FACEBOOK_LOGIN), eq(externalId), any()))
        .thenReturn(original);
    when(providers.renew(eq(original), any())).thenReturn(original);
    when(providers.collect(original)).thenReturn(measurement());
  }

  private void link() {
    scheduler.metaLinked(new MetaDtos.Connected(UUID.randomUUID(), channel, master, "AUTHORIZED"),
        "FACEBOOK", OAuthFlow.FACEBOOK_LOGIN, externalId,
        new MetaDtos.Proof("user", "proof", Instant.now().plusSeconds(600), Set.of(), List.of()));
  }

  @Test
  void queuesOnLinkPersistsZeroAndRefreshesWithoutARequest() throws Exception {
    link();
    var before = call(owner, get(PORTAL + "/metrics"), null, 200).path("data").get(0);
    assertThat(before.path("syncStatus").asText()).isEqualTo("PENDING");
    assertThat(scheduler.runOne()).isTrue();
    assertThat(scheduler.runOne()).isFalse();
    assertThat(call(other, get(PORTAL + "/metrics"), null, 200).path("data").size()).isZero();
    var first = call(owner, get(PORTAL + "/metrics"), null, 200).path("data").get(0);
    assertThat(first.path("followers").path("value").asInt(-1)).isZero();
    assertThat(first.path("views").path("value").asInt()).isEqualTo(25);
    assertThat(jdbc.queryForObject("""
        select next_run between now()+interval '23 hours' and now()+interval '25 hours'
          from creator_channel_metric_grant where creator_id=?
        """, Boolean.class, channel)).isTrue();
    scheduledNow();
    var rotated = new MetricGrant("FACEBOOK", externalId, "long-grant-secret", null, Set.of(),
        null, null, false, true);
    when(providers.renew(eq(original), any())).thenReturn(rotated);
    when(providers.collect(rotated)).thenThrow(new IllegalStateException("provider timeout"));
    assertThat(scheduler.runOne()).isTrue();
    var after = call(owner, get(PORTAL + "/metrics"), null, 200).path("data").get(0);
    assertThat(after.path("views").path("value").asInt()).isEqualTo(25);
    assertThat(after.path("views").path("status").asText()).isEqualTo("FAILED");
    assertThat(jdbc.queryForObject("""
        select next_run between now()+interval '14 minutes' and now()+interval '16 minutes'
          from creator_channel_metric_grant where creator_id=?
        """, Boolean.class, channel)).isTrue();
    UUID revision = jdbc.queryForObject("select revision from creator_channel_metric_grant where creator_id=?",
        UUID.class, channel);
    String encrypted = jdbc.queryForObject("select credential from creator_channel_metric_grant where creator_id=?",
        String.class, channel);
    assertThat(encrypted).doesNotContain("long-grant-secret");
    assertThat(cipher.decrypt(channel, revision, encrypted)).isEqualTo(rotated);
  }

  @Test
  void oneWorkerClaimsTheChannelAndUnlinkPreventsAnInFlightWrite() throws Exception {
    link();
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    when(providers.collect(original)).thenAnswer(invocation -> {
      started.countDown();
      if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("test timed out");
      return measurement();
    });
    try (var executor = Executors.newSingleThreadExecutor()) {
      var job = executor.submit(scheduler::runOne);
      try {
        assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(scheduler.runOne()).isFalse();
        call(owner, delete(PORTAL + "/" + channel), null, 204);
      } finally {
        release.countDown();
      }
      assertThat(job.get(10, TimeUnit.SECONDS)).isTrue();
    }
    assertThat(jdbc.queryForObject("select count(*) from creator_channel_metric where creator_id=?",
        Integer.class, channel)).isZero();
    assertThat(jdbc.queryForObject("select count(*) from creator_channel_metric_grant where creator_id=?",
        Integer.class, channel)).isZero();
  }

  @Test
  void revokedGrantStopsTheWorkerAndLeavesTheLastMeasurementVisible() throws Exception {
    link();
    assertThat(scheduler.runOne()).isTrue();
    scheduledNow();
    when(providers.renew(eq(original), any())).thenThrow(new ChannelMetricProviders.ReauthorizationRequired());
    assertThat(scheduler.runOne()).isTrue();
    var last = call(owner, get(PORTAL + "/metrics"), null, 200).path("data").get(0);
    assertThat(last.path("syncStatus").asText()).isEqualTo("REAUTH_REQUIRED");
    assertThat(last.path("views").path("value").asInt()).isEqualTo(25);
    assertThat(scheduler.runOne()).isFalse();
  }

  private void scheduledNow() {
    jdbc.update("update creator_channel_metric_grant set next_run=now()-interval '1 second' where creator_id=?", channel);
  }

  private ChannelMetricResult measurement() {
    return new ChannelMetricResult(new ChannelMetricResult.Value(BigDecimal.ZERO, AVAILABLE),
        new ChannelMetricResult.Value(new BigDecimal("25"), AVAILABLE), 2);
  }
}
