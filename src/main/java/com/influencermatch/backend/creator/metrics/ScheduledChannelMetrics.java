package com.influencermatch.backend.creator.metrics;

import static com.influencermatch.backend.creator.metrics.ChannelMetricResult.Status.*;

import com.influencermatch.backend.creator.client.provider.TikTokSandboxProofProvider;
import com.influencermatch.backend.creator.meta.MetaDtos;
import com.influencermatch.backend.creator.meta.OAuthFlow;
import jakarta.annotation.PreDestroy;
import java.sql.Timestamp;
import java.time.*;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Slf4j
@Service
public class ScheduledChannelMetrics {
  private final JdbcTemplate db;
  private final CreatorChannelMetrics snapshots;
  private final ChannelMetricProviders providers;
  private final MetricGrantCipher cipher;
  private final Clock clock;
  private final TransactionTemplate tx;
  private final AtomicBoolean running = new AtomicBoolean();
  private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();

  @Value("${application.channel-metrics.worker-enabled:true}")
  private boolean workerEnabled;

  ScheduledChannelMetrics(JdbcTemplate db, CreatorChannelMetrics snapshots, ChannelMetricProviders providers,
      MetricGrantCipher cipher, Clock clock, PlatformTransactionManager manager) {
    this.db = db;
    this.snapshots = snapshots;
    this.providers = providers;
    this.cipher = cipher;
    this.clock = clock;
    tx = new TransactionTemplate(manager);
  }

  record Job(UUID channel, UUID master, LocalDateTime authorizedAt, UUID revision,
      UUID lease, String credential, int failures) {}

  public boolean enabled(String platform) {
    return cipher.configured() && providers.enabled(platform);
  }

  public String metaConsent(String url, String platform, OAuthFlow flow) {
    return enabled(platform) ? providers.consentForLink(url, platform, flow) : url;
  }

  public String tiktokConsent(String url) {
    return enabled("TIKTOK") ? providers.tiktokConsentForLink(url) : url;
  }

  public void metaLinked(MetaDtos.Connected link, String platform, OAuthFlow flow, String id, MetaDtos.Proof proof) {
    register(link.creatorId(), link.masterId(), platform, id, () -> providers.metaGrant(platform, flow, id, proof));
  }

  public void tiktokLinked(UUID creator, UUID master, String externalId, TikTokSandboxProofProvider.Authorization proof) {
    register(creator, master, "TIKTOK", externalId, () -> providers.tiktokGrant(proof, clock.instant()));
  }

  private void register(UUID channel, UUID master, String platform, String id, Supplier<MetricGrant> supplied) {
    if (!enabled(platform)) return;
    try {
      MetricGrant grant = supplied.get();
      tx.executeWithoutResult(status -> {
        var links = db.query("""
            select authorized_at from creator where id=? and master_id=? and platform=? and external_id=?
              and source_type='AUTHORIZED' and authorized_at is not null and is_stable_id=true for update
            """, (rs, row) -> rs.getObject(1, LocalDateTime.class), channel, master, platform, id);
        if (links.isEmpty()) return;
        UUID revision = UUID.randomUUID();
        String payload = grant == null ? null : cipher.encrypt(channel, revision, grant);
        db.update("""
            insert into creator_channel_metric_grant as previous
              (creator_id, master_id, authorized_at, revision, credential, next_run, status)
            values (?,?,?,?,?,?,?)
            on conflict (creator_id) do update set master_id=excluded.master_id,
              authorized_at=excluded.authorized_at, revision=excluded.revision,
              credential=excluded.credential, next_run=excluded.next_run, status=excluded.status,
              lease_id=null, lease_until=null, failures=0
            where excluded.credential is not null or previous.credential is null
              or (previous.master_id, previous.authorized_at)<>(excluded.master_id, excluded.authorized_at)
            """, channel, master, links.getFirst(), revision, payload,
            payload == null ? null : timestamp(clock.instant()), payload == null ? "REAUTH_REQUIRED" : "PENDING");
      });
      dispatch();
    } catch (RuntimeException error) {
      log.warn("Could not schedule metrics after channel verification: platform={}, errorType={}",
          platform, error.getClass().getSimpleName());
    }
  }

  @Scheduled(initialDelayString = "PT10S", fixedDelayString = "PT1M")
  void dispatch() {
    if (!workerEnabled || !cipher.configured() || !running.compareAndSet(false, true)) return;
    worker.execute(() -> {
      try {
        pruneUnlinked();
        for (int index = 0; index < 3 && runOne(); index++) {
          // Bound each batch so other application work is not starved.
        }
      } catch (RuntimeException error) {
        log.warn("Channel metrics worker stopped its batch: errorType={}", error.getClass().getSimpleName());
      } finally {
        running.set(false);
      }
    });
  }

  boolean runOne() {
    Job job = tx.execute(status -> claim());
    if (job == null) return false;
    try {
      var current = cipher.decrypt(job.channel(), job.revision(), job.credential());
      var renewed = providers.renew(current, clock.instant());
      // Persist rotated credentials before reading metrics. A failed stats request must not lose the new token.
      if (renewed != current && !Boolean.TRUE.equals(tx.execute(status -> persistRenewal(job, renewed)))) return true;
      var result = providers.collect(renewed);
      boolean reauthorize = result.followers().status() == PERMISSION_REQUIRED
          && result.views().status() == PERMISSION_REQUIRED;
      finish(job, result, reauthorize);
    } catch (ChannelMetricProviders.ReauthorizationRequired
        | com.influencermatch.backend.exception.ForbiddenException error) {
      finish(job, ChannelMetricResult.failed(PERMISSION_REQUIRED), true);
    } catch (RuntimeException error) {
      log.warn("Channel metrics update failed: errorType={}", error.getClass().getSimpleName());
      finish(job, ChannelMetricResult.failed(FAILED), false);
    }
    return true;
  }

  private Job claim() {
    var now = clock.instant();
    UUID lease = UUID.randomUUID();
    var rows = db.query("""
        select g.creator_id, g.master_id, g.authorized_at, g.revision, g.credential, g.failures
          from creator_channel_metric_grant g
          join creator c on c.id=g.creator_id and c.master_id=g.master_id and c.authorized_at=g.authorized_at
          join creator_master m on m.id=c.master_id join "user" u on u.id=m.user_id
         where g.credential is not null and g.next_run<=? and (g.lease_until is null or g.lease_until<=?)
           and c.source_type='AUTHORIZED' and u.role='CREATOR' and u.status='ACTIVE' and u.email_verified
           and ((c.platform='FACEBOOK' and ?) or (c.platform='INSTAGRAM' and ?) or (c.platform='TIKTOK' and ?))
           and not exists (select 1 from role_permission_override
             where role='CREATOR' and permission='CLAIM_CREATOR_PROFILE' and not enabled)
         order by g.next_run, g.creator_id limit 1 for update of g skip locked
        """, (rs, row) -> new Job(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
          rs.getObject(3, LocalDateTime.class), rs.getObject(4, UUID.class), lease,
          rs.getString(5), rs.getInt(6)), timestamp(now), timestamp(now), enabled("FACEBOOK"),
        enabled("INSTAGRAM"), enabled("TIKTOK"));
    if (rows.isEmpty()) return null;
    var job = rows.getFirst();
    db.update("update creator_channel_metric_grant set lease_id=?, lease_until=? where creator_id=?",
        lease, timestamp(now.plus(Duration.ofMinutes(5))), job.channel());
    return job;
  }

  private boolean persistRenewal(Job job, MetricGrant grant) {
    if (!lockedOwner(job)) return false;
    return db.update("""
        update creator_channel_metric_grant set credential=?
        where creator_id=? and revision=? and lease_id=? and lease_until>?
        """, cipher.encrypt(job.channel(), job.revision(), grant), job.channel(), job.revision(), job.lease(),
        timestamp(clock.instant())) == 1;
  }

  private void finish(Job job, ChannelMetricResult result, boolean reauthorize) {
    tx.executeWithoutResult(status -> {
      if (!lockedOwner(job)) return;
      boolean retry = !reauthorize && (result.followers().status() == FAILED || result.views().status() == FAILED);
      int failures = retry ? Math.min(6, job.failures() + 1) : 0;
      long delay = retry ? Math.min(360, 15L << (failures - 1)) : 1440;
      var now = clock.instant();
      int changed = db.update("""
          update creator_channel_metric_grant set status=?, failures=?, next_run=?,
            lease_id=null, lease_until=null, credential=case when ? then null else credential end
          where creator_id=? and revision=? and lease_id=? and lease_until>?
          """, reauthorize ? "REAUTH_REQUIRED" : "ACTIVE", failures,
          reauthorize ? null : timestamp(now.plus(Duration.ofMinutes(delay))), reauthorize,
          job.channel(), job.revision(), job.lease(), timestamp(now));
      if (changed == 1) snapshots.save(job.channel(), job.master(), job.authorizedAt(), result);
    });
  }

  private boolean lockedOwner(Job job) {
    return !db.queryForList("""
        select c.id from creator c join creator_master m on m.id=c.master_id join "user" u on u.id=m.user_id
        where c.id=? and c.master_id=? and c.authorized_at=? and c.source_type='AUTHORIZED'
          and u.role='CREATOR' and u.status='ACTIVE' and u.email_verified
          and not exists (select 1 from role_permission_override
            where role='CREATOR' and permission='CLAIM_CREATOR_PROFILE' and not enabled)
        for update of c
        """, UUID.class, job.channel(), job.master(), job.authorizedAt()).isEmpty();
  }

  private void pruneUnlinked() {
    db.update("""
        delete from creator_channel_metric_grant g where not exists
          (select 1 from creator c where c.id=g.creator_id and c.master_id=g.master_id
           and c.authorized_at=g.authorized_at and c.source_type='AUTHORIZED')
        """);
  }

  @PreDestroy void shutdown() { worker.shutdownNow(); }

  private static Timestamp timestamp(Instant date) { return Timestamp.from(date); }
}
