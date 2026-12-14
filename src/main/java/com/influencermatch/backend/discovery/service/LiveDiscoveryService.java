package com.influencermatch.backend.discovery.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencermatch.backend.creator.client.CrawlerServiceClient;
import com.influencermatch.backend.creator.repository.CreatorRepository;
import com.influencermatch.backend.discovery.controller.CreatorDiscoveryController;
import com.influencermatch.backend.discovery.dto.DiscoverySearchRequest;
import com.influencermatch.backend.exception.*;
import com.influencermatch.backend.relationship.service.CampaignOwnershipService;
import com.influencermatch.backend.security.permission.*;
import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Network calls never run inside a database transaction; only verified results are exposed. */
@Service @RequiredArgsConstructor
public class LiveDiscoveryService {
  private final CreatorDiscoveryService discovery;
  private final CreatorRepository creators;
  private final CrawlerServiceClient crawler;
  private final LiveDiscoveryStore store;
  private final CampaignOwnershipService ownership;
  private final ObjectMapper json;
  @Value("${creator-activity.discovery-inactive-days:90}")
  private int inactiveDays = 90;

  public Map<String, Object> start(UUID campaignId, UUID requestId, DiscoverySearchRequest parameters) {
    Permissions.require(Permission.SEARCH_CREATOR);
    ownership.requireOwned(campaignId);
    var actor = Permissions.actor().getId();
    var query = parameters.toBuilder().page(0).size(50).build();
    var targets = new ArrayList<Map<String, Object>>();
    var ids = discovery.discoverCreators(campaignId, query).stream()
        .map(candidate -> candidate.getCreatorId() != null ? candidate.getCreatorId() : candidate.getId())
        .distinct().toList();
    var accounts = ids.isEmpty() ? Map.<UUID, com.influencermatch.backend.creator.model.Creator>of()
        : creators.findAllById(ids).stream().collect(java.util.stream.Collectors.toMap(
            com.influencermatch.backend.creator.model.Creator::getId, c -> c));
    for (var id : ids) {
      Optional.ofNullable(accounts.get(id)).filter(c -> !c.isDiscoveryHidden()
          && Set.of("TIKTOK", "FACEBOOK", "INSTAGRAM").contains(c.getPlatform())
          && c.getExternalId() != null && c.getUserName() != null).ifPresent(c ->
          targets.add(Map.of("creator_id", c.getId().toString(), "platform", c.getPlatform(),
              "username", c.getUserName(), "expected_external_id", c.getExternalId(), "inactive_days", inactiveDays)));
    }
    var reservation = store.reserve(requestId, campaignId, actor, write(parameters), write(targets), inactiveDays);
    if (!reservation.created()) return status(campaignId, reservation.id());
    if (targets.isEmpty()) {
      store.dispatched(requestId, "");
      return finish(campaignId, requestId, actor, store.get(requestId, campaignId, actor),
          Map.of("result", Map.of("results", List.of())));
    }
    try {
      var queued = crawler.startDiscoveryRefresh(targets);
      var task = queued == null ? null : queued.get("taskId");
      if (!(task instanceof String taskId)) throw new IllegalStateException("Missing crawler task");
      UUID.fromString(taskId);
      store.dispatched(requestId, taskId);
      return Map.of("jobId", requestId, "status", "RUNNING", "processed", 0, "total", targets.size());
    } catch (Exception error) {
      store.failed(requestId);
      throw new BusinessException(ErrorCode.CRAWLER_UNAVAILABLE,
          "Chưa khởi động được bước xác minh Creator. Vui lòng thử lại.");
    }
  }

  public Map<String, Object> status(UUID campaignId, UUID requestId) {
    Permissions.require(Permission.SEARCH_CREATOR);
    ownership.requireOwned(campaignId);
    var actor = Permissions.actor().getId();
    var row = store.get(requestId, campaignId, actor);
    String status = row.get("status").toString();
    if ("COMPLETED".equals(status)) return read(row.get("result"), new TypeReference<>() {});
    if ("FAILED".equals(status)) return Map.of("jobId", requestId, "status", "FAILED");
    if ("RESERVED".equals(status)) {
      // A restart during dispatch must not leave the browser polling forever.
      if (createdAt(row).isBefore(Instant.now().minusSeconds(600))) {
        store.failed(requestId);
        return Map.of("jobId", requestId, "status", "FAILED");
      }
      return Map.of("jobId", requestId, "status", "RUNNING", "processed", 0);
    }
    if (createdAt(row).isBefore(Instant.now().minusSeconds(7200))) {
      store.failed(requestId);
      return Map.of("jobId", requestId, "status", "FAILED");
    }
    var response = crawler.discoveryRefreshStatus(row.get("crawler_task_id").toString());
    if (response == null) throw new BusinessException(ErrorCode.CRAWLER_UNAVAILABLE, "Chưa lấy được tiến trình xác minh.");
    if ("FAILED".equals(response.get("status"))) {
      store.failed(requestId);
      return Map.of("jobId", requestId, "status", "FAILED");
    }
    if (!"COMPLETED".equals(response.get("status")))
      return Map.of("jobId", requestId, "status", "RUNNING",
          "processed", response.getOrDefault("processed", 0), "total", response.getOrDefault("total", 0));
    return finish(campaignId, requestId, actor, row, response);
  }

  private Map<String, Object> finish(UUID campaign, UUID requestId, UUID actor,
      Map<String, Object> row, Map<String, Object> response) {
    List<Map<String, Object>> targets = read(row.get("targets"), new TypeReference<>() {});
    var expected = new HashMap<String, String>();
    for (var target : targets) expected.put(target.get("creator_id").toString(), target.get("expected_external_id").toString());
    var verified = new HashSet<UUID>();
    int hidden = 0;
    int days = ((Number) row.get("inactive_days")).intValue();
    var result = response.get("result");
    if (!(result instanceof Map<?, ?> payload) || !(payload.get("results") instanceof List<?> outcomes))
      throw new BusinessException(ErrorCode.CRAWLER_UNAVAILABLE, "Kết quả xác minh không hợp lệ.");
    var handled = new HashSet<String>();
    for (var item : outcomes) {
      if (!(item instanceof Map<?, ?> outcome)) continue;
      String id = String.valueOf(outcome.get("creatorId"));
      if (!expected.containsKey(id) || !handled.add(id) || !expected.get(id).equals(outcome.get("externalId"))) continue;
      var creatorId = UUID.fromString(id);
      Instant lastPost;
      try { lastPost = OffsetDateTime.parse(outcome.get("lastPostedAt").toString()).toInstant(); }
      catch (Exception invalidDate) { continue; }
      if (lastPost.isAfter(Instant.now())) continue;
      if ("INACTIVE".equals(outcome.get("status"))
          && Boolean.TRUE.equals(outcome.get("allPostDatesKnown"))
          && outcome.get("unpinnedPostCount") instanceof Number count && count.intValue() >= 3
          && !lastPost.isAfter(Instant.now().minus(Duration.ofDays(days)))) {
        store.hideInactive(creatorId, actor, days);
        hidden++;
      } else if ("ACTIVE".equals(outcome.get("status"))
          && lastPost.isAfter(Instant.now().minus(Duration.ofDays(days)))
          && Boolean.TRUE.equals(outcome.get("databaseSynced"))
          && store.hasFreshSnapshot(creatorId, createdAt(row))) {
        verified.add(creatorId);
      }
    }
    DiscoverySearchRequest parameters = read(row.get("parameters"), new TypeReference<>() {});
    // Query again: cards, filtering and ordering must use the newly stored snapshot.
    var fresh = discovery.discoverCreators(campaign, parameters.toBuilder().page(0).size(50).build());
    var cards = fresh.stream().filter(p -> verified.contains(p.getCreatorId() != null ? p.getCreatorId() : p.getId()))
        .map(CreatorDiscoveryController::toCard).toList();
    var page = Map.of("content", cards, "number", 0, "size", 50,
        "totalElements", cards.size(), "totalPages", cards.isEmpty() ? 0 : 1);
    var completed = Map.<String, Object>of("jobId", requestId, "status", "COMPLETED",
        "processed", targets.size(), "total", targets.size(), "hidden", hidden,
        "unverified", Math.max(0, targets.size() - verified.size() - hidden), "inactiveDays", days, "result", page);
    store.complete(requestId, write(completed), write(outcomes));
    return completed;
  }

  private static Instant createdAt(Map<String, Object> row) {
    var value = row.get("created_at");
    return value instanceof OffsetDateTime dt ? dt.toInstant() : ((java.sql.Timestamp) value).toInstant();
  }
  private String write(Object value) {
    try { return json.writeValueAsString(value); }
    catch (Exception error) { throw new IllegalStateException("Cannot serialize discovery request", error); }
  }
  private <T> T read(Object value, TypeReference<T> type) {
    try { return json.readValue(value.toString(), type); }
    catch (Exception error) { throw new IllegalStateException("Cannot read discovery request", error); }
  }
}
