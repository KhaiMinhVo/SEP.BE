package com.influencermatch.backend.creator.metrics;

import com.influencermatch.backend.security.permission.Permissions;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.*;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CreatorChannelMetrics {
  private final JdbcTemplate db;
  private final ChannelMetricProviders providers;
  private final MetricGrantCipher cipher;
  private final Clock clock;

  @Value("${application.channel-metrics.crawler-enabled:true}")
  private boolean crawlerEnabled;

  public record Metric(BigDecimal value, String status, String source, Instant updatedAt) {}

  public record Channel(UUID channelId, boolean syncAvailable, Metric followers, Metric views,
      Integer videoCount, Instant lastAttemptAt, String syncStatus) {}

  @Transactional(readOnly = true)
  public List<Channel> list() {
    return db.query("""
        select c.id, c.platform, c.is_stable_id, c.authorized_at, m.followers, m.followers_at, m.followers_status,
               m.avg_views, m.views_count, m.views_at, m.views_status, m.attempted_at,
               m.followers_source, m.views_source, g.status as sync_status
          from creator c join creator_master owner on owner.id=c.master_id
          left join creator_channel_metric m on m.creator_id=c.id and m.master_id=c.master_id
            and m.authorized_at=c.authorized_at
          left join creator_channel_metric_grant g on g.creator_id=c.id and g.master_id=c.master_id
            and g.authorized_at=c.authorized_at
         where owner.user_id=? and c.source_type='AUTHORIZED'
        """, (rs, row) -> new Channel(
          rs.getObject("id", UUID.class), rs.getBoolean("is_stable_id")
              && rs.getTimestamp("authorized_at") != null && providers.enabled(rs.getString("platform"), crawlerEnabled)
              && (cipher.configured() || crawlerEnabled && "TIKTOK".equals(rs.getString("platform"))),
          readMetric(rs.getBigDecimal("followers"), rs.getString("followers_status"), rs.getTimestamp("followers_at"),
              rs.getString("followers_source")),
          readMetric(rs.getBigDecimal("avg_views"), rs.getString("views_status"), rs.getTimestamp("views_at"),
              rs.getString("views_source")),
          rs.getObject("views_count", Integer.class),
          instant(rs.getTimestamp("attempted_at")),
          rs.getString("sync_status") != null ? rs.getString("sync_status") : "NOT_AUTHORIZED"),
        Permissions.actor().getId());
  }

  private Metric readMetric(BigDecimal value, String status, Timestamp timestamp, String source) {
    return new Metric(value, status == null ? "NO_DATA" : status,
        value == null ? null : source, instant(timestamp));
  }

  void save(UUID creator, UUID master, LocalDateTime authorizedAt, ChannelMetricResult result) {
    var now = Timestamp.from(clock.instant());
    var followers = result.followers();
    var views = result.views();
    db.update("""
        insert into creator_channel_metric as old
          (creator_id, master_id, authorized_at, followers, followers_at, followers_status,
           avg_views, views_count, views_at, views_status, attempted_at, followers_source, views_source)
        values (?,?,?,?,?,?,?,?,?,?,?,?,?)
        on conflict (creator_id) do update set master_id=excluded.master_id,
          authorized_at=excluded.authorized_at,
          followers=coalesce(excluded.followers,
            case when (old.master_id, old.authorized_at)=(excluded.master_id, excluded.authorized_at) then old.followers end),
          followers_at=coalesce(excluded.followers_at,
            case when (old.master_id, old.authorized_at)=(excluded.master_id, excluded.authorized_at) then old.followers_at end),
          followers_status=excluded.followers_status,
          followers_source=coalesce(excluded.followers_source,
            case when (old.master_id, old.authorized_at)=(excluded.master_id, excluded.authorized_at) then old.followers_source end),
          avg_views=coalesce(excluded.avg_views,
            case when (old.master_id, old.authorized_at)=(excluded.master_id, excluded.authorized_at) then old.avg_views end),
          views_at=coalesce(excluded.views_at,
            case when (old.master_id, old.authorized_at)=(excluded.master_id, excluded.authorized_at) then old.views_at end),
          views_count=coalesce(excluded.views_count,
            case when (old.master_id, old.authorized_at)=(excluded.master_id, excluded.authorized_at) then old.views_count end),
          views_status=excluded.views_status,
          views_source=coalesce(excluded.views_source,
            case when (old.master_id, old.authorized_at)=(excluded.master_id, excluded.authorized_at) then old.views_source end),
          attempted_at=excluded.attempted_at
        """, creator, master, authorizedAt,
        followers.number() == null ? null : followers.number().longValueExact(),
        followers.number() == null ? null : now, followers.status().name(), views.number(),
        result.sampleSize(), views.number() == null ? null : now, views.status().name(), now,
        followers.source(), views.source());
  }

  private static Instant instant(Timestamp value) {
    return value == null ? null : value.toInstant();
  }
}
