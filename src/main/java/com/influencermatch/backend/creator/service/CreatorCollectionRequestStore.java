package com.influencermatch.backend.creator.service;

import com.influencermatch.backend.brand.repository.BrandProfileRepository;
import com.influencermatch.backend.creator.repository.CreatorRepository;
import com.influencermatch.backend.exception.ConflictException;
import com.influencermatch.backend.exception.ErrorCode;
import com.influencermatch.backend.exception.NotFoundException;
import com.influencermatch.backend.exception.ValidationException;
import com.influencermatch.backend.relationship.service.CampaignOwnershipService;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CreatorCollectionRequestStore {
  private final CampaignOwnershipService ownership;
  private final BrandProfileRepository brands;
  private final CreatorRepository creators;
  private final JdbcTemplate jdbc;
  private final Clock clock;

  public static final int CAMPAIGN_LIMIT = 5;
  public record Request(UUID id, UUID campaignId, UUID creatorId, String platform, String username,
      String taskId, String status, Instant requestedAt, boolean created, boolean shortlistAdded) {}

  private List<Request> read(String where, Object... args) {
    return jdbc.query("SELECT * FROM creator_collection_request WHERE " + where,
        (rs, row) -> new Request(rs.getObject("id", UUID.class), rs.getObject("campaign_id", UUID.class),
            rs.getObject("creator_id", UUID.class),
            rs.getString("platform"), rs.getString("username"), rs.getString("task_id"),
            rs.getString("status"), rs.getTimestamp("requested_at").toInstant(), false,
            rs.getBoolean("shortlist_added")), args);
  }

  @Transactional
  public Request reserve(UUID campaignId, UUID key, String platform, String username) {
    var campaign = ownership.requireOwned(campaignId);
    var brandId = campaign.getBrandProfile().getId();
    brands.lockForBilling(brandId).orElseThrow(() -> new NotFoundException("Brand not found"));

    var prior = read("id=?", key);
    if (!prior.isEmpty()) {
      Request request = prior.getFirst();
      if (!request.campaignId().equals(campaignId) || !request.platform().equals(platform)
          || !request.username().equalsIgnoreCase(username))
        throw new ValidationException("Idempotency key belongs to another creator request");
      return request;
    }

    var existing = creators.findDiscoverableByPlatformAndUsername(platform, username);
    if (!existing.isEmpty()) {
      var creator = existing.getFirst();
      return new Request(key, campaignId, creator.getId(), platform, username,
          null, "FOUND", clock.instant(), false, false);
    }

    var pending = read("brand_profile_id=? AND campaign_id=? AND platform=? AND lower(username)=lower(?) "
        + "AND status IN ('RESERVED','QUEUED','COLLECTING') AND requested_at>? "
        + "ORDER BY requested_at DESC LIMIT 1", brandId, campaignId, platform, username,
        Timestamp.from(clock.instant().minusSeconds(600)));
    if (!pending.isEmpty()) return pending.getFirst();

    long used = countForCampaign(campaignId);
    if (used >= CAMPAIGN_LIMIT)
      throw new ConflictException(ErrorCode.QUOTA_EXCEEDED,
          "Chiến dịch đã dùng đủ 5 lượt thêm creator ngoài hệ thống.");

    Instant now = clock.instant();
    jdbc.update("INSERT INTO creator_collection_request(id,brand_profile_id,campaign_id,"
            + "platform,username,status,requested_at) VALUES(?,?,?,?,?,'RESERVED',?)",
        key, brandId, campaignId, platform, username, Timestamp.from(now));
    return new Request(key, campaignId, null, platform, username, null,
        "RESERVED", now, true, false);
  }

  @Transactional
  public void dispatched(Request request, boolean accepted, String taskId) {
    jdbc.update("UPDATE creator_collection_request SET status=?,task_id=?,dispatched_at=? "
            + "WHERE id=? AND status='RESERVED'",
        accepted ? "QUEUED" : "DISPATCH_FAILED", taskId,
        Timestamp.from(clock.instant()), request.id());
  }

  @Transactional(readOnly = true)
  public List<Request> list(UUID campaignId) {
    var campaign = ownership.requireOwned(campaignId);
    return read("brand_profile_id=? AND campaign_id=? ORDER BY requested_at DESC LIMIT 10",
        campaign.getBrandProfile().getId(), campaignId);
  }

  @Transactional
  public void updateStatus(UUID requestId, String status, UUID creatorId) {
    if (!Set.of("QUEUED", "COLLECTING", "FOUND", "FAILED").contains(status)) return;
    jdbc.update("UPDATE creator_collection_request SET status=?,creator_id=COALESCE(?,creator_id), "
            + "completed_at=CASE WHEN ? IN ('FOUND','FAILED') THEN ? ELSE completed_at END WHERE id=?",
        status, creatorId, status, Timestamp.from(clock.instant()), requestId);
  }

  public long countForCampaign(UUID campaignId) {
    Long count = jdbc.queryForObject("SELECT COUNT(*) FROM creator_collection_request "
        + "WHERE campaign_id=? AND status IN ('RESERVED','QUEUED','COLLECTING','FOUND')", Long.class, campaignId);
    return count == null ? 0 : count;
  }

  @Transactional
  public void markAddedToShortlist(UUID requestId) {
    jdbc.update("UPDATE creator_collection_request SET shortlist_added=true WHERE id=?", requestId);
  }
}
