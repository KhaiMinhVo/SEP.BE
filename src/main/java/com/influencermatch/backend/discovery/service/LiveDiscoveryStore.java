package com.influencermatch.backend.discovery.service;

import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service @RequiredArgsConstructor
public class LiveDiscoveryStore {
  private final JdbcTemplate jdbc;
  public record Reservation(UUID id, boolean created) {}

  public Map<String, Object> get(UUID id, UUID campaign, UUID actor) {
    var rows = jdbc.queryForList("SELECT * FROM discovery_live_request WHERE id=? AND campaign_id=? AND actor_id=?",
        id, campaign, actor);
    if (rows.isEmpty()) throw new com.influencermatch.backend.exception.NotFoundException("Discovery request not found");
    return rows.getFirst();
  }

  @Transactional
  public Reservation reserve(UUID id, UUID campaign, UUID actor, String parameters, String targets, int inactiveDays) {
    // Serialize duplicate submissions (including React StrictMode/reloads) for one Brand.
    jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", Object.class, actor.toString());
    var existing = jdbc.queryForList("SELECT id FROM discovery_live_request WHERE id=?", UUID.class, id);
    if (!existing.isEmpty()) return new Reservation(existing.getFirst(), false);
    jdbc.update("UPDATE discovery_live_request SET status='FAILED',completed_at=CURRENT_TIMESTAMP "
        + "WHERE actor_id=? AND status IN ('RESERVED','QUEUED') "
        + "AND created_at<CURRENT_TIMESTAMP-interval '2 hours'", actor);
    var pending = jdbc.queryForList("SELECT id FROM discovery_live_request WHERE campaign_id=? AND actor_id=? "
        + "AND parameters=?::jsonb AND status IN ('RESERVED','QUEUED') ORDER BY created_at DESC LIMIT 1",
        UUID.class, campaign, actor, parameters);
    if (!pending.isEmpty()) return new Reservation(pending.getFirst(), false);
    jdbc.update("INSERT INTO discovery_live_request(id,campaign_id,actor_id,parameters,targets,inactive_days,status) "
        + "VALUES(?,?,?,?::jsonb,?::jsonb,?,'RESERVED') ON CONFLICT(id) DO NOTHING",
        id, campaign, actor, parameters, targets, inactiveDays);
    return new Reservation(id, true);
  }

  public void dispatched(UUID id, String taskId) {
    jdbc.update("UPDATE discovery_live_request SET status='QUEUED',crawler_task_id=? WHERE id=? AND status='RESERVED'", taskId, id);
  }

  public void failed(UUID id) {
    jdbc.update("UPDATE discovery_live_request SET status='FAILED',completed_at=CURRENT_TIMESTAMP "
        + "WHERE id=? AND status IN ('RESERVED','QUEUED')", id);
  }

  public boolean hasFreshSnapshot(UUID creatorId, Instant requestedAt) {
    return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM public_creator_metric "
        + "WHERE creator_id=? AND collected_at>=?)", Boolean.class, creatorId,
        java.sql.Timestamp.from(requestedAt)));
  }

  @Transactional
  public void hideInactive(UUID creatorId, UUID actor, int days) {
    int changed = jdbc.update("UPDATE creator SET discovery_hidden=true WHERE id=? AND discovery_hidden=false", creatorId);
    if (changed == 1) jdbc.update("INSERT INTO creator_visibility_audit(id,creator_id,actor_id,hidden,reason) VALUES(?,?,?,?,?)",
        UUID.randomUUID(), creatorId, actor, true,
        "Discovery live verification: no post in the last " + days + " days");
  }

  public void complete(UUID id, String result, String checks) {
    jdbc.update("UPDATE discovery_live_request SET status='COMPLETED',result=?::jsonb,checks=?::jsonb,completed_at=CURRENT_TIMESTAMP "
        + "WHERE id=? AND status='QUEUED'", result, checks, id);
  }
}
