package com.influencermatch.backend.cooperation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencermatch.backend.audit.service.AuditService;
import com.influencermatch.backend.exception.BusinessException;
import com.influencermatch.backend.exception.ForbiddenException;
import com.influencermatch.backend.exception.NotFoundException;
import com.influencermatch.backend.exception.ValidationException;
import com.influencermatch.backend.security.permission.Permission;
import com.influencermatch.backend.support.TestActors;
import com.influencermatch.backend.user.enums.Role;
import com.influencermatch.backend.user.model.User;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.core.context.SecurityContextHolder;

class SubmissionVideoFeedbackUnitTest {

  private final Instant fixedNow = Instant.parse("2026-12-04T01:00:00Z");
  private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

  private User brandOwner;
  private User otherBrand;
  private User creatorUser;
  private UUID collaborationId;
  private UUID campaignId;
  private UUID deliverableId;
  private UUID submissionId;

  private String collabStatus;
  private boolean creatorCanAccess;
  private final List<String> auditActions = new ArrayList<>();
  private final List<String> executedSelects = new ArrayList<>();
  private final List<String> insertedHistoryProofs = new ArrayList<>();
  private final List<ExecutionDtos.SubmissionComment> storedComments = new ArrayList<>();
  private final Map<String, JsonNode> idempotencyCache = new HashMap<>();

  private ExecutionHistoryReader history;
  private CollaborationExecution execution;
  private CollaborationExecutionController controller;

  @BeforeEach
  void setUp() {
    brandOwner = TestActors.user(Role.BRAND);
    otherBrand = TestActors.user(Role.BRAND);
    creatorUser = TestActors.user(Role.CREATOR);
    collaborationId = UUID.randomUUID();
    campaignId = UUID.randomUUID();
    deliverableId = UUID.randomUUID();
    submissionId = UUID.randomUUID();
    collabStatus = "IN_PROGRESS";
    creatorCanAccess = true;
    auditActions.clear();
    executedSelects.clear();
    insertedHistoryProofs.clear();
    storedComments.clear();
    idempotencyCache.clear();

    JdbcTemplate fakeJdbc =
        new JdbcTemplate() {
          @Override
          public List<Map<String, Object>> queryForList(String sql, Object... args) {
            executedSelects.add(sql);
            if (sql.contains("select c.creator_id,c.master_id,c.management_mode,c.contract_policy")) {
              Map<String, Object> row = new HashMap<>();
              row.put("creator_id", UUID.randomUUID());
              row.put("master_id", UUID.randomUUID());
              row.put("management_mode", "COLLABORATIVE");
              row.put("contract_policy", "NONE");
              row.put("committed_kpi_type", "VIEWS");
              row.put("committed_kpi_target", 10000L);
              row.put("brand_profile_id", UUID.randomUUID());
              return List.of(row);
            }
            if (sql.contains("from collaboration_outcome_revision")
                && sql.contains("where collaboration_id=? and revision=?")) {
              Map<String, Object> row = new HashMap<>();
              row.put("source", "SELF_REPORTED");
              row.put("payload", "{\"currency\":\"VND\",\"financialConfirmed\":true}");
              row.put("calculation", "{\"views\":12000,\"actualCost\":1000000}");
              return List.of(row);
            }
            if (sql.contains("from collaboration c join campaign ca")) {
              if (args.length > 0 && collaborationId.equals(args[0])) {
                Map<String, Object> row = new HashMap<>();
                row.put("id", collaborationId);
                row.put("campaign_id", campaignId);
                row.put("brand_user_id", brandOwner.getId());
                row.put("status", collabStatus);
                row.put("campaign_status", "ACTIVE");
                return List.of(row);
              }
              return List.of();
            }
            if (sql.contains("from rbac_guard")
                || sql.contains("from \"user\" where id=? for update")
                || sql.contains("from campaign where id=? for update")
                || sql.contains("from collaboration where id=? for update")) {
              return List.of(Map.of("id", UUID.randomUUID()));
            }
            if (sql.contains("from collaboration_submission s")) {
              if (args.length == 3
                  && collaborationId.equals(args[0])
                  && deliverableId.equals(args[1])
                  && submissionId.equals(args[2])) {
                return List.of(Map.of("id", submissionId));
              }
              return List.of();
            }
            if (sql.contains("from collaboration_deliverable where collaboration_id=?")) {
              Map<String, Object> unit = new HashMap<>();
              unit.put("id", deliverableId);
              unit.put("acceptance_checklist", "[\"Brand safe\"]");
              return List.of(unit);
            }
            if (sql.contains("from collaboration_submission a join collaboration_deliverable d")) {
              Map<String, Object> sub = new HashMap<>();
              sub.put("id", submissionId);
              sub.put("deliverable_id", deliverableId);
              sub.put("revision", 1L);
              return List.of(sub);
            }
            if (sql.contains("from collaboration_submission_comment c")) {
              List<Map<String, Object>> rows = new ArrayList<>();
              for (var c : sortedComments()) {
                Map<String, Object> r = new HashMap<>();
                r.put("id", c.id());
                r.put("submission_id", c.submissionId());
                r.put("timestamp_seconds", c.timestampSeconds());
                r.put("content", c.content());
                r.put("actor_role", c.actorRole());
                r.put("author_name", c.authorName());
                r.put("created_at", Timestamp.from(c.createdAt()));
                rows.add(r);
              }
              return rows;
            }
            return List.of();
          }

          @Override
          public int update(String sql, Object... args) {
            if (sql.contains("insert into collaboration_submission_comment")) {
              UUID id = (UUID) args[0];
              UUID subId = (UUID) args[1];
              String role = (String) args[3];
              int ts = (Integer) args[4];
              String text = (String) args[5];
              Instant created = ((Timestamp) args[6]).toInstant();
              storedComments.add(
                  new ExecutionDtos.SubmissionComment(
                      id,
                      subId,
                      ts,
                      text,
                      role,
                      "BRAND".equals(role) ? "Brand Studio" : "Creator Studio",
                      created));
            } else if (sql.contains("insert into historical_campaign")) {
              insertedHistoryProofs.add((String) args[7]);
            }
            return 1;
          }

          @Override
          public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
            if (sql.contains("from collaboration_submission_comment")) {
              UUID targetSub = (UUID) args[0];
              @SuppressWarnings("unchecked")
              List<T> out =
                  (List<T>)
                      sortedComments().stream()
                          .filter(c -> targetSub.equals(c.submissionId()))
                          .toList();
              return out;
            }
            return List.of();
          }
        };

    DealStore store = new DealStore(fakeJdbc, json, Clock.fixed(fixedNow, ZoneOffset.UTC));
    AuditService fakeAudit =
        new AuditService(null, json) {
          @Override
          public void record(
              String action,
              String entityType,
              UUID entityId,
              Object oldValue,
              Object newValue,
              String reason) {
            auditActions.add(action);
          }
        };
    history = new ExecutionHistoryReader(store);
    DealService fakeDeals =
        new DealService(store, null, fakeAudit, null, null, history, null) {
          @Override
          public void fresh(Permission required) {}

          @Override
          public void requireCreatorContractReady(UUID collabId) {}

          @Override
          public boolean canAccessCollaboration(UUID userId, UUID collabId) {
            return creatorCanAccess && creatorUser.getId().equals(userId);
          }

          @Override
          JsonNode replay(String scope, String key, Object body) {
            return idempotencyCache.get(scope + ":" + key);
          }

          @Override
          JsonNode remembered(String scope, String key, Object body, Object response) {
            JsonNode tree = json.valueToTree(response);
            idempotencyCache.put(scope + ":" + key, tree);
            return tree;
          }
        };

    execution = new CollaborationExecution(store, fakeDeals, null, fakeAudit, history, null);
    controller = new CollaborationExecutionController(execution, null);
  }

  private List<ExecutionDtos.SubmissionComment> sortedComments() {
    return storedComments.stream()
        .sorted(
            Comparator.comparingInt(ExecutionDtos.SubmissionComment::timestampSeconds)
                .thenComparing(ExecutionDtos.SubmissionComment::createdAt)
                .thenComparing(ExecutionDtos.SubmissionComment::id))
        .toList();
  }

  @AfterEach
  void tearDown() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void brandAndCreatorAddListAndReplayTimestampedFeedbackComments() {
    TestActors.authenticate(brandOwner);

    // Brand adds 00:42 first, then 00:15 with idempotency key
    var c42 =
        controller
            .addSubmissionComment(
                collaborationId,
                deliverableId,
                submissionId,
                new ExecutionDtos.CreateSubmissionComment(42, "Thêm CTA ở cuối video"),
                null)
            .getBody()
            .data();
    assertThat(c42.timestampSeconds()).isEqualTo(42);
    assertThat(c42.actorRole()).isEqualTo("BRAND");

    var c15 =
        controller
            .addSubmissionComment(
                collaborationId,
                deliverableId,
                submissionId,
                new ExecutionDtos.CreateSubmissionComment(
                    15, "  Cảnh cận sản phẩm hơi tối, tăng sáng  "),
                "idem-15")
            .getBody()
            .data();
    var c15Replay =
        controller
            .addSubmissionComment(
                collaborationId,
                deliverableId,
                submissionId,
                new ExecutionDtos.CreateSubmissionComment(
                    15, "  Cảnh cận sản phẩm hơi tối, tăng sáng  "),
                "idem-15")
            .getBody()
            .data();
    assertThat(c15Replay.id()).isEqualTo(c15.id());
    assertThat(c15.content()).isEqualTo("Cảnh cận sản phẩm hơi tối, tăng sáng");

    // Creator replies at 00:15
    TestActors.authenticate(creatorUser);
    var reply =
        controller
            .addSubmissionComment(
                collaborationId,
                deliverableId,
                submissionId,
                new ExecutionDtos.CreateSubmissionComment(15, "Đã chỉnh sáng lại cảnh 00:15"),
                null)
            .getBody()
            .data();
    assertThat(reply.actorRole()).isEqualTo("CREATOR");

    // GET returns comments sorted by timestampSeconds ASC (15, 15, 42)
    var listed =
        controller.submissionComments(collaborationId, deliverableId, submissionId).getBody().data();
    assertThat(listed).hasSize(3);
    assertThat(listed.stream().map(ExecutionDtos.SubmissionComment::timestampSeconds).toList())
        .containsExactly(15, 15, 42);
    assertThat(auditActions).hasSize(3).containsOnly("SUBMISSION_COMMENT_ADDED");

    // ExecutionHistoryReader attaches sorted comments to each submission
    var units = history.units(collaborationId);
    @SuppressWarnings("unchecked")
    var submissions = (List<Map<String, Object>>) units.get(0).get("submissions");
    @SuppressWarnings("unchecked")
    var embedded = (List<Map<String, Object>>) submissions.get(0).get("comments");
    assertThat(embedded).hasSize(3);
    assertThat(embedded.get(0).get("timestamp_seconds")).isEqualTo(15);
  }

  @Test
  void enforcesOwnershipMissingSubmissionBlankContentAndActiveCollaborationState() {
    // Unrelated brand rejected with ForbiddenException
    TestActors.authenticate(otherBrand);
    assertThatThrownBy(
            () -> execution.submissionComments(collaborationId, deliverableId, submissionId))
        .isInstanceOf(ForbiddenException.class);

    // Unassigned creator rejected with ForbiddenException
    creatorCanAccess = false;
    TestActors.authenticate(creatorUser);
    assertThatThrownBy(
            () -> execution.submissionComments(collaborationId, deliverableId, submissionId))
        .isInstanceOf(ForbiddenException.class);

    // Missing submission rejected with NotFoundException
    TestActors.authenticate(brandOwner);
    assertThatThrownBy(
            () -> execution.submissionComments(collaborationId, deliverableId, UUID.randomUUID()))
        .isInstanceOf(NotFoundException.class);

    // Blank content rejected with ValidationException
    assertThatThrownBy(
            () ->
                execution.addSubmissionComment(
                    collaborationId,
                    deliverableId,
                    submissionId,
                    new ExecutionDtos.CreateSubmissionComment(15, "   "),
                    null))
        .isInstanceOf(ValidationException.class);

    // Non-IN_PROGRESS collaboration rejected with conflict BusinessException
    collabStatus = "COMPLETED";
    assertThatThrownBy(
            () ->
                execution.addSubmissionComment(
                    collaborationId,
                    deliverableId,
                    submissionId,
                    new ExecutionDtos.CreateSubmissionComment(15, "Late feedback"),
                    null))
        .isInstanceOf(BusinessException.class);
  }

  @Test
  void recordCompletionEvidenceSelectsContractPolicyWithoutNullPointer() throws Exception {
    UUID outcomeId = UUID.randomUUID();
    UUID reviewId = UUID.randomUUID();
    var review = new ExecutionDtos.FinalReview(2L, 3L, 5, 5, true, "Tot", List.of("Đúng hạn"));

    execution.recordCompletionEvidence(
        collaborationId, outcomeId, 3L, reviewId, review, Timestamp.from(fixedNow));

    assertThat(executedSelects)
        .anyMatch(sql -> sql.contains("c.contract_policy"));
    assertThat(insertedHistoryProofs).hasSize(1);
    JsonNode proof = json.readTree(insertedHistoryProofs.get(0));
    assertThat(proof.path("contractPolicy").asText()).isEqualTo("NONE");
    assertThat(proof.path("completionMethod").asText()).isEqualTo("WITH_REVIEW");
    assertThat(proof.path("overallRating").asInt()).isEqualTo(5);
  }
}
