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
  private final LinkedChannelCrawlerMetrics crawler;
  private final MetricGrantCipher cipher;
  private final Clock clock;
  private final TransactionTemplate tx;
  private final AtomicBoolean running = new AtomicBoolean();
  private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();

  @Value("${application.channel-metrics.worker-enabled:true}")
  private boolean workerEnabled;

  @Value("${application.channel-metrics.crawler-enabled:true}")
  private boolean crawlerEnabled;

  ScheduledChannelMetrics(JdbcTemplate db, CreatorChannelMetrics snapshots, ChannelMetricProviders providers,
      LinkedChannelCrawlerMetrics crawler, MetricGrantCipher cipher, Clock clock, PlatformTransactionManager manager) {
    this.db = db;
    this.snapshots = snapshots;
    this.providers = providers;
    this.crawler = crawler;
    this.cipher = cipher;
    this.clock = clock;
    tx = new TransactionTemplate(manager);
  }

  record Job(UUID channel, UUID master, LocalDateTime authorizedAt, UUID revision,
      UUID lease, String credential, int failures, String platform, String externalId, String username) {}

  public boolean enabled(String platform) {
    return providers.enabled(platform, crawlerEnabled)
        && (cipher.configured() || crawlerEnabled && "TIKTOK".equals(platform));
  }

  public String metaConsent(String url, String platform, OAuthFlow flow) {
    return enabled(platform) ? providers.consentForLink(url, platform, flow, crawlerEnabled) : url;
  }

  public String tiktokConsent(String url) {
    return !crawlerEnabled && enabled("TIKTOK") ? providers.tiktokConsentForLink(url) : url;
  }

  public void metaLinked(MetaDtos.Connected link, String platform, OAuthFlow flow, String id, MetaDtos.Proof proof) {
    register(link.creatorId(), link.masterId(), platform, id, () -> providers.metaGrant(platform, flow, id, proof));
  }

  public void tiktokLinked(UUID creator, UUID master, String externalId, TikTokSandboxProofProvider.Authorization proof) {
    if (!crawlerEnabled && proof == null) return;
    register(creator, master, "TIKTOK", externalId,
        () -> crawlerEnabled ? null : providers.tiktokGrant(proof, clock.instant()));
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
              or excluded.status='PENDING'
              or (previous.master_id, previous.authorized_at)<>(excluded.master_id, excluded.authorized_at)
            """, channel, master, links.getFirst(), revision, payload,
            payload != null || crawlerEnabled ? timestamp(clock.instant()) : null,
            payload != null || crawlerEnabled ? "PENDING" : "REAUTH_REQUIRED");
      });
      dispatch();
    } catch (RuntimeException error) {
      log.warn("Could not schedule metrics after channel verification: platform={}, errorType={}",
          platform, error.getClass().getSimpleName());
    }
  }

  @Scheduled(initialDelayString = "PT10S", fixedDelayString = "PT1M")
  void dispatch() {
    if (!workerEnabled || !running.compareAndSet(false, true)) return;
    worker.execute(() -> {
      try {
        pruneUnlinked();
        recoverTikTokCrawlerJobs();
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

  void recoverTikTokCrawlerJobs() {
    if (!crawlerEnabled || !enabled("TIKTOK")) return;
    // Previous Production callbacks verified ownership without scheduling the crawler.
    db.update("""
        insert into creator_channel_metric_grant as previous
          (creator_id, master_id, authorized_at, revision, next_run, status)
        select c.id, c.master_id, c.authorized_at, gen_random_uuid(), ?, 'PENDING'
        from creator c join creator_master m on m.id=c.master_id
          join "user" u on u.id=m.user_id
        where c.platform='TIKTOK' and c.source_type='AUTHORIZED' and c.is_stable_id
          and c.authorized_at is not null and m.status='ACTIVE'
          and u.role='CREATOR' and u.status='ACTIVE' and u.email_verified
          and not exists (select 1 from role_permission_override
            where role='CREATOR' and permission='CLAIM_CREATOR_PROFILE' and not enabled)
          and not exists (select 1 from creator_channel_metric_grant g
            where g.creator_id=c.id and g.master_id=c.master_id and g.authorized_at=c.authorized_at
              and g.status<>'REAUTH_REQUIRED')
          and exists (select 1 from creator_effective_identity_evidence e
            where e.creator_id=c.id and e.owner_id=m.user_id and e.verified_at is not null
              and e.status='ACTIVE' and e.method in ('TIKTOK_OAUTH_SANDBOX', 'TIKTOK_OAUTH_PRODUCTION'))
        order by c.id for update of c skip locked
        on conflict (creator_id) do update set master_id=excluded.master_id,
          authorized_at=excluded.authorized_at, revision=excluded.revision, credential=null,
          next_run=excluded.next_run, status=excluded.status, lease_id=null, lease_until=null, failures=0
        where (previous.master_id, previous.authorized_at)<>(excluded.master_id, excluded.authorized_at)
          or previous.status='REAUTH_REQUIRED' and (previous.lease_until is null or previous.lease_until<=excluded.next_run)
        """, timestamp(clock.instant()));
  }

  boolean runOne() {
    Job job = tx.execute(status -> claim());
    if (job == null) return false;
    if (crawlerEnabled) {
      collectWithCrawler(job);
      return true;
    }
    try {
      var current = cipher.decrypt(job.channel(), job.revision(), job.credential());
      var renewed = providers.renew(current, clock.instant());
      // Persist rotated credentials before reading metrics. A failed stats request must not lose the new token.
      if (renewed != current && !Boolean.TRUE.equals(tx.execute(status -> persistRenewal(job, renewed)))) return true;
      var result = providers.collect(renewed);
      if (result.views().status() == NO_DATA && providers.hasNoVideos(renewed))
        result = ChannelMetricResult.noVideos(result.followers(), "PLATFORM_API");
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

  private void collectWithCrawler(Job job) {
    boolean tiktok = "TIKTOK".equals(job.platform());
    var publicMetrics = crawler.collect(job.platform(), job.externalId(), job.username());
    var result = tiktok ? publicMetrics : readPlatformMetrics(job, publicMetrics);
    finish(job, result, !tiktok && result.followers().status() == PERMISSION_REQUIRED);
  }

  private ChannelMetricResult readPlatformMetrics(Job job, ChannelMetricResult publicMetrics) {
    var followers = ChannelMetricResult.Value.unavailable(PERMISSION_REQUIRED);
    if (job.credential() != null) {
      try {
        var current = cipher.decrypt(job.channel(), job.revision(), job.credential());
        var renewed = providers.renew(current, clock.instant());
        if (renewed != current && !Boolean.TRUE.equals(tx.execute(status -> persistRenewal(job, renewed))))
          return new ChannelMetricResult(ChannelMetricResult.Value.unavailable(FAILED),
              publicMetrics.views(), publicMetrics.sampleSize());
        followers = providers.followers(renewed);
        // A missing view sample can only become zero with separate proof from a media list.
        if (publicMetrics.views().number() == null && providers.hasNoVideos(renewed))
          return ChannelMetricResult.noVideos(followers, "PLATFORM_API");
      } catch (ChannelMetricProviders.ReauthorizationRequired
          | com.influencermatch.backend.exception.ForbiddenException error) {
        followers = ChannelMetricResult.Value.unavailable(PERMISSION_REQUIRED);
      } catch (RuntimeException error) {
        log.warn("Channel followers update failed: platform={}, errorType={}", job.platform(), error.getClass().getSimpleName());
        followers = ChannelMetricResult.Value.unavailable(FAILED);
      }
    }
    return new ChannelMetricResult(followers, publicMetrics.views(), publicMetrics.sampleSize());
  }

  private Job claim() {
    var now = clock.instant();
    UUID lease = UUID.randomUUID();
    var rows = db.query("""
        select g.creator_id, g.master_id, g.authorized_at, g.revision, g.credential, g.failures,
               c.platform, c.external_id, c.user_name
          from creator_channel_metric_grant g
          join creator c on c.id=g.creator_id and c.master_id=g.master_id and c.authorized_at=g.authorized_at
          join creator_master m on m.id=c.master_id join "user" u on u.id=m.user_id
         where (? or g.credential is not null) and g.next_run<=? and (g.lease_until is null or g.lease_until<=?)
           and c.source_type='AUTHORIZED' and c.is_stable_id
           and u.role='CREATOR' and u.status='ACTIVE' and u.email_verified
           and ((c.platform='FACEBOOK' and ?) or (c.platform='INSTAGRAM' and ?) or (c.platform='TIKTOK' and ?))
           and not exists (select 1 from role_permission_override
             where role='CREATOR' and permission='CLAIM_CREATOR_PROFILE' and not enabled)
         order by g.next_run, g.creator_id limit 1 for update of g skip locked
        """, (rs, row) -> new Job(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
          rs.getObject(3, LocalDateTime.class), rs.getObject(4, UUID.class), lease,
          rs.getString(5), rs.getInt(6), rs.getString(7), rs.getString(8), rs.getString(9)),
        crawlerEnabled, timestamp(now), timestamp(now), enabled("FACEBOOK"),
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
      boolean continueRunning = !reauthorize || crawlerEnabled;
      boolean retry = continueRunning && (result.followers().status() == FAILED || result.views().status() == FAILED);
      int failures = retry ? Math.min(6, job.failures() + 1) : 0;
      long delay = retry ? Math.min(360, 15L << (failures - 1)) : 1440;
      var now = clock.instant();
      int changed = db.update("""
          update creator_channel_metric_grant set status=?, failures=?, next_run=?,
            lease_id=null, lease_until=null, credential=case when ? then null else credential end
          where creator_id=? and revision=? and lease_id=? and lease_until>?
          """, reauthorize ? "REAUTH_REQUIRED" : "ACTIVE", failures,
          continueRunning ? timestamp(now.plus(Duration.ofMinutes(delay))) : null, reauthorize,
          job.channel(), job.revision(), job.lease(), timestamp(now));
      if (changed == 1) snapshots.save(job.channel(), job.master(), job.authorizedAt(), result);
    });
  }

  private boolean lockedOwner(Job job) {
    return !db.queryForList("""
        select c.id from creator c join creator_master m on m.id=c.master_id join "user" u on u.id=m.user_id
        where c.id=? and c.master_id=? and c.authorized_at=? and c.source_type='AUTHORIZED'
          and c.is_stable_id and c.platform=? and c.external_id=?
          and u.role='CREATOR' and u.status='ACTIVE' and u.email_verified
          and not exists (select 1 from role_permission_override
            where role='CREATOR' and permission='CLAIM_CREATOR_PROFILE' and not enabled)
        for update of c
        """, UUID.class, job.channel(), job.master(), job.authorizedAt(), job.platform(), job.externalId()).isEmpty();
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
