package com.influencermatch.backend.copilot.adapters.collaboration;

import com.fasterxml.jackson.databind.JsonNode;
import com.influencermatch.backend.campaign.history.CampaignHistoryService;
import com.influencermatch.backend.campaign.history.HistoryDtos;
import com.influencermatch.backend.cooperation.CollaborationExecution;
import com.influencermatch.backend.cooperation.PostMetricCollections;
import com.influencermatch.backend.copilot.context.AuthenticatedActor;
import com.influencermatch.backend.copilot.context.AuthorizedCopilotContext;
import com.influencermatch.backend.copilot.context.CopilotIntent;
import com.influencermatch.backend.copilot.core.CopilotDomain;
import com.influencermatch.backend.copilot.core.CopilotMode;
import com.influencermatch.backend.copilot.core.CopilotStatus;
import com.influencermatch.backend.copilot.dto.CopilotActionDto;
import com.influencermatch.backend.copilot.dto.CopilotChatResponse;
import com.influencermatch.backend.copilot.dto.CopilotContextRequest;
import com.influencermatch.backend.copilot.dto.CopilotConversationTurn;
import com.influencermatch.backend.copilot.dto.CopilotFactDto;
import com.influencermatch.backend.copilot.dto.CopilotSectionDto;
import com.influencermatch.backend.copilot.provider.CopilotPromptContext;
import com.influencermatch.backend.copilot.registry.CopilotDomainAdapter;
import com.influencermatch.backend.copilot.registry.CopilotDomainMetadata;
import com.influencermatch.backend.copilot.registry.CopilotEvidence;
import com.influencermatch.backend.exception.ForbiddenException;
import com.influencermatch.backend.exception.NotFoundException;
import com.influencermatch.backend.exception.ValidationException;
import com.influencermatch.backend.security.permission.Permission;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * Domain adapter for COLLABORATION_PERFORMANCE (WF-03, Owner: Văn).
 *
 * <p>Read-only explanatory copilot grounded strictly in authorized services:
 * <ul>
 *   <li>{@link CollaborationExecution#read(UUID)} (enforces Brand/Creator RBAC and strips Brand-private financials for Creators)
 *   <li>{@link PostMetricCollections#history(UUID, UUID)} (exposes collector provenance, errors, and fallback guidance)
 *   <li>{@link CampaignHistoryService#detail(UUID, org.springframework.security.core.Authentication)} (Brand campaign report view)
 * </ul>
 * Never recalculates ROI/KPIs, never approves deliverables or accepts outcomes, and never adjudicates disputes.
 */
@Component
@RequiredArgsConstructor
public class CollaborationPerformanceCopilotAdapter implements CopilotDomainAdapter {

  private static final String EXEC_SOURCE_REF = "cooperation.collaboration_execution";
  private static final String COLLECTOR_SOURCE_REF = "cooperation.post_metric_collections";
  private static final String REPORT_SOURCE_REF = "campaign.history_report";

  private static final List<String> KPI_NAMES = List.of("views", "clicks", "likes", "comments", "shares");

  private static final CopilotIntent PROGRESS_INQUIRY = new CopilotIntent("PROGRESS_DELIVERABLES");
  private static final CopilotIntent KPI_PROVENANCE_INQUIRY = new CopilotIntent("KPI_PROVENANCE_EVIDENCE");
  private static final CopilotIntent ACCEPTANCE_REPORT_INQUIRY = new CopilotIntent("ACCEPTANCE_REPORT");
  private static final CopilotIntent ISSUES_DISPUTE_INQUIRY = new CopilotIntent("ISSUES_DISPUTE_GUIDANCE");
  private static final CopilotIntent GENERAL_INQUIRY = new CopilotIntent("GENERAL_INQUIRY");

  private final CollaborationExecution collaborationExecution;
  private final PostMetricCollections postMetricCollections;
  private final CampaignHistoryService campaignHistoryService;
  private final Clock clock;

  @Override
  public CopilotDomain domain() {
    return CopilotDomain.COLLABORATION_PERFORMANCE;
  }

  @Override
  public Set<String> supportedIntents() {
    return Set.of(
        PROGRESS_INQUIRY.name(),
        KPI_PROVENANCE_INQUIRY.name(),
        ACCEPTANCE_REPORT_INQUIRY.name(),
        ISSUES_DISPUTE_INQUIRY.name(),
        GENERAL_INQUIRY.name());
  }

  @Override
  public CopilotDomainMetadata metadata() {
    return new CopilotDomainMetadata(
        CopilotDomain.COLLABORATION_PERFORMANCE,
        "WF-03",
        "Văn",
        true,
        "Hợp tác & Hiệu quả Nghiệm thu (WF-03)",
        "Collaboration & Performance (WF-03)",
        "Giải thích tiến độ ấn phẩm, chỉ số KPI & nguồn thu thập, bằng chứng bài đăng, trạng thái nghiệm thu và hướng dẫn xử lý vấn đề phát sinh.",
        "Explain deliverable progress, KPI metrics & provenance, publication evidence, acceptance status, and issue/dispute action guidance.",
        List.of(
            "Tiến độ các ấn phẩm và trạng thái nghiệm thu hiện tại ra sao?",
            "Chỉ số bài đăng có nguồn từ đâu và còn trường nào thiếu dữ liệu?",
            "Có vấn đề phát sinh hoặc bước nào cần thực hiện tiếp theo?"),
        List.of(
            "What is the current deliverable progress and acceptance status?",
            "What is the provenance of the post metrics and which fields are missing?",
            "Are there any open issues or next actions required?"));
  }

  public record ParsedEntityScope(UUID collaborationId, UUID deliverableId) {}

  public static ParsedEntityScope parseEntityScope(String entityType, String entityId) {
    if (entityId == null || entityId.isBlank()) {
      return null;
    }
    String raw = entityId.trim();
    if (raw.contains(":")) {
      String[] parts = raw.split(":", 2);
      return new ParsedEntityScope(parseUuid(parts[0], "collaborationId"), parseUuid(parts[1], "deliverableId"));
    }
    if (entityType != null
        && !entityType.isBlank()
        && !Set.of("COLLABORATION", "DELIVERABLE", "CAMPAIGN_REPORT")
            .contains(entityType.trim().toUpperCase(Locale.ROOT))) {
      throw new ValidationException("Unsupported entityType for COLLABORATION_PERFORMANCE");
    }
    if ("CAMPAIGN_REPORT".equalsIgnoreCase(entityType != null ? entityType.trim() : "")) {
      return null;
    }
    return new ParsedEntityScope(parseUuid(raw, "collaborationId"), null);
  }

  private static UUID parseUuid(String raw, String fieldName) {
    try {
      return UUID.fromString(raw.trim());
    } catch (IllegalArgumentException ex) {
      throw new ValidationException("Invalid UUID for " + fieldName);
    }
  }

  @Override
  public AuthorizedCopilotContext resolveContext(
      AuthenticatedActor actor,
      CopilotContextRequest request,
      String workflow,
      String locale) {
    if (!actor.isBrand() && !actor.isCreator()) {
      throw new ForbiddenException("Collaboration & Performance Copilot is restricted to Brand and Creator roles");
    }
    if (request == null) {
      throw new ValidationException("Context with collaboration entityId or campaignId is required");
    }

    ParsedEntityScope entityScope = parseEntityScope(request.entityType(), request.entityId());
    String resolvedWorkflow = (workflow == null || workflow.isBlank()) ? "WF-03" : workflow.trim();

    if (entityScope != null) {
      if (actor.isBrand() && !actor.hasPermission(Permission.MANAGE_OWN_COLLABORATION)) {
        throw new ForbiddenException("Brand account lacks MANAGE_OWN_COLLABORATION permission");
      }
      if (actor.isCreator() && !actor.hasPermission(Permission.RESPOND_OWN_COOPERATION)) {
        throw new ForbiddenException("Creator account lacks RESPOND_OWN_COOPERATION permission");
      }
      String normalizedEntityId =
          entityScope.deliverableId() != null
              ? entityScope.collaborationId() + ":" + entityScope.deliverableId()
              : entityScope.collaborationId().toString();
      String normalizedType =
          entityScope.deliverableId() != null ? "DELIVERABLE" : "COLLABORATION";
      String contextKey =
          "COLLABORATION_PERFORMANCE:"
              + normalizedType
              + ":"
              + normalizedEntityId
              + ":"
              + actor.role().name()
              + ":"
              + actor.userId();
      return new AuthorizedCopilotContext(
          contextKey,
          CopilotDomain.COLLABORATION_PERFORMANCE,
          resolvedWorkflow,
          request.campaignId(),
          normalizedType,
          normalizedEntityId,
          request.recommendationRunId(),
          locale,
          actor);
    }

    // Campaign-level report inquiry (Brand only)
    if (request.campaignId() != null) {
      if (!actor.isBrand() || !actor.hasPermission(Permission.VIEW_OWN_CAMPAIGN)) {
        throw new ForbiddenException("Campaign performance report inquiry requires an authorized Brand account");
      }
      UUID campaignId = request.campaignId();
      String contextKey =
          "COLLABORATION_PERFORMANCE:CAMPAIGN_REPORT:"
              + campaignId
              + ":BRAND:"
              + actor.userId();
      return new AuthorizedCopilotContext(
          contextKey,
          CopilotDomain.COLLABORATION_PERFORMANCE,
          resolvedWorkflow,
          campaignId,
          "CAMPAIGN_REPORT",
          campaignId.toString(),
          request.recommendationRunId(),
          locale,
          actor);
    }

    throw new ValidationException(
        "collaboration entityId (or Brand campaignId) is required for COLLABORATION_PERFORMANCE");
  }

  @Override
  public CopilotIntent resolveIntent(String sanitizedQuestion) {
    if (sanitizedQuestion == null || sanitizedQuestion.isBlank()) {
      return GENERAL_INQUIRY;
    }
    String q = sanitizedQuestion.toLowerCase(Locale.ROOT);
    if (containsAny(q, "khiếu nại", "tranh chấp", "dispute", "complaint", "hủy", "chấm dứt", "terminate",
        "ngoại lệ", "đăng sớm", "vấn đề", "lỗi", "issue", "chưa nhận tiền", "thanh toán")) {
      return ISSUES_DISPUTE_INQUIRY;
    }
    if (containsAny(q, "nghiệm thu", "accept", "roi", "roas", "cpm", "cpe", "gmv", "doanh thu", "chi phí", "báo cáo", "report")) {
      return ACCEPTANCE_REPORT_INQUIRY;
    }
    if (containsAny(q, "kpi", "metric", "chỉ số", "view", "like", "comment", "share", "click", "nguồn",
        "provenance", "crawl", "thu thập", "bằng chứng", "link", "bài đăng")) {
      return KPI_PROVENANCE_INQUIRY;
    }
    if (containsAny(q, "tiến độ", "progress", "deliverable", "ấn phẩm", "bản nháp", "duyệt", "deadline", "hạn")) {
      return PROGRESS_INQUIRY;
    }
    return GENERAL_INQUIRY;
  }

  private static boolean containsAny(String haystack, String... needles) {
    for (String needle : needles) {
      if (haystack.contains(needle)) return true;
    }
    return false;
  }

  @Override
  public CopilotEvidence collectEvidence(AuthorizedCopilotContext context, CopilotIntent intent) {
    if ("CAMPAIGN_REPORT".equals(context.entityType()) && context.campaignId() != null) {
      return collectCampaignReportEvidence(context, intent);
    }
    ParsedEntityScope scope = parseEntityScope(context.entityType(), context.entityId());
    if (scope == null) {
      throw new ValidationException("Valid collaboration entityId required");
    }
    return collectCollaborationEvidence(context, intent, scope.collaborationId(), scope.deliverableId());
  }

  private CopilotEvidence collectCollaborationEvidence(
      AuthorizedCopilotContext context,
      CopilotIntent intent,
      UUID collaborationId,
      UUID focusedDeliverableId) {
    String observedAt = Instant.now(clock).toString();
    boolean en = "en".equals(context.locale());
    boolean isBrand = context.actor().isBrand();

    JsonNode snapshot = collaborationExecution.read(collaborationId);
    if (snapshot == null || !snapshot.isObject()) {
      return CopilotEvidence.unavailable(
          context,
          intent,
          "COLLABORATION_SNAPSHOT_UNAVAILABLE",
          List.of(
              en
                  ? "Collaboration execution data is currently unavailable."
                  : "Dữ liệu thực thi hợp tác hiện không khả dụng."),
          defaultActions(context, null),
          observedAt);
    }

    UUID campaignId = parseOptionalUuid(snapshot.path("campaignId").asText(null));
    String status = textOrNull(snapshot, "status");
    long executionRevision = snapshot.path("executionRevision").asLong(0L);
    String paymentStatus = textOrNull(snapshot, "paymentStatus");
    String managementMode = textOrNull(snapshot, "managementMode");

    JsonNode deliverables = snapshot.path("deliverables");
    int totalDeliverables = deliverables.isArray() ? deliverables.size() : 0;
    int approvedCount = 0;
    int submittedCount = 0;
    int changesRequestedCount = 0;
    int publishedCount = 0;
    int unacknowledgedEarlyPubCount = 0;
    JsonNode focusedDeliverable = null;

    if (deliverables.isArray()) {
      for (JsonNode unit : deliverables) {
        String uStatus = unit.path("status").asText("");
        if ("APPROVED".equals(uStatus)) approvedCount++;
        else if ("SUBMITTED".equals(uStatus)) submittedCount++;
        else if ("CHANGES_REQUESTED".equals(uStatus)) changesRequestedCount++;

        JsonNode currentPub = findCurrentPublication(unit);
        if (currentPub != null) {
          publishedCount++;
          if (currentPub.path("earlyPublication").asBoolean(false)
              && !currentPub.path("exceptionAcknowledged").asBoolean(false)) {
            unacknowledgedEarlyPubCount++;
          }
        }
        if (focusedDeliverableId != null
            && focusedDeliverableId.toString().equals(unit.path("id").asText(""))) {
          focusedDeliverable = unit;
        }
      }
      if (focusedDeliverable == null && focusedDeliverableId != null) {
        throw new NotFoundException("Deliverable not found in this collaboration");
      }
      if (focusedDeliverable == null && deliverables.size() > 0) {
        focusedDeliverable = deliverables.get(0);
      }
    }

    int openExitRequests = 0;
    if (snapshot.path("exitRequests").isArray()) {
      for (JsonNode req : snapshot.path("exitRequests")) {
        if (req.path("resolvedAt").isMissingNode() || req.path("resolvedAt").isNull()) {
          openExitRequests++;
        }
      }
    }

    JsonNode outcomes = snapshot.path("outcomeRevisions");
    JsonNode latestOutcome =
        outcomes.isArray() && outcomes.size() > 0 ? outcomes.get(outcomes.size() - 1) : null;
    Long latestOutcomeRevision =
        latestOutcome != null && latestOutcome.path("revision").canConvertToLong()
            ? latestOutcome.path("revision").asLong()
            : null;

    JsonNode activeAcceptance = null;
    if (snapshot.path("acceptances").isArray()) {
      for (JsonNode acc : snapshot.path("acceptances")) {
        if (acc.path("reopenedAt").isMissingNode() || acc.path("reopenedAt").isNull()) {
          activeAcceptance = acc;
        }
      }
    }

    List<CopilotFactDto> facts = new ArrayList<>();
    facts.add(fact("collaboration_status", en ? "Collaboration Status" : "Trạng thái hợp tác", status, null, EXEC_SOURCE_REF, observedAt));
    facts.add(fact("execution_revision", en ? "Execution Revision" : "Phiên bản thực thi (Revision)", String.valueOf(executionRevision), null, EXEC_SOURCE_REF, observedAt));
    facts.add(fact("management_mode", en ? "Management Mode" : "Chế độ quản lý", managementMode, null, EXEC_SOURCE_REF, observedAt));
    facts.add(fact("payment_status", en ? "Payment Status" : "Trạng thái thanh toán", paymentStatus, null, EXEC_SOURCE_REF, observedAt));
    facts.add(fact("deliverables_total", en ? "Total Deliverables" : "Tổng số ấn phẩm", String.valueOf(totalDeliverables), en ? "items" : "ấn phẩm", EXEC_SOURCE_REF, observedAt));
    facts.add(fact("deliverables_approved", en ? "Approved Deliverables" : "Ấn phẩm đã duyệt", String.valueOf(approvedCount), en ? "items" : "ấn phẩm", EXEC_SOURCE_REF, observedAt));
    facts.add(fact("deliverables_published", en ? "Published Deliverables" : "Ấn phẩm đã có link đăng", String.valueOf(publishedCount), en ? "items" : "ấn phẩm", EXEC_SOURCE_REF, observedAt));
    facts.add(fact("deliverables_pending_review", en ? "Drafts Awaiting Approval" : "Bản nháp chờ duyệt", String.valueOf(submittedCount), en ? "items" : "ấn phẩm", EXEC_SOURCE_REF, observedAt));
    facts.add(fact("deliverables_changes_requested", en ? "Changes Requested" : "Ấn phẩm yêu cầu chỉnh sửa", String.valueOf(changesRequestedCount), en ? "items" : "ấn phẩm", EXEC_SOURCE_REF, observedAt));
    facts.add(fact("open_exit_requests", en ? "Open Termination Requests" : "Yêu cầu chấm dứt đang mở", String.valueOf(openExitRequests), null, EXEC_SOURCE_REF, observedAt));
    facts.add(fact("unacknowledged_early_publications", en ? "Unacknowledged Early Publications" : "Bài đăng sớm chưa xác nhận ngoại lệ", String.valueOf(unacknowledgedEarlyPubCount), null, EXEC_SOURCE_REF, observedAt));

    String acceptanceState =
        activeAcceptance != null
            ? "ACCEPTED"
            : (latestOutcome != null ? "PENDING_ACCEPTANCE" : "NO_OUTCOME_RECORDED");
    facts.add(fact("acceptance_status", en ? "Acceptance Status" : "Trạng thái nghiệm thu", acceptanceState, null, EXEC_SOURCE_REF, observedAt));
    facts.add(
        fact(
            "accepted_outcome_revision",
            en ? "Accepted Outcome Revision" : "Phiên bản kết quả đã nghiệm thu",
            activeAcceptance != null && activeAcceptance.path("outcomeRevision").canConvertToLong()
                ? String.valueOf(activeAcceptance.path("outcomeRevision").asLong())
                : null,
            null,
            EXEC_SOURCE_REF,
            observedAt));
    facts.add(
        fact(
            "latest_outcome_revision",
            en ? "Latest Outcome Revision" : "Phiên bản kết quả mới nhất",
            latestOutcomeRevision != null ? String.valueOf(latestOutcomeRevision) : null,
            null,
            EXEC_SOURCE_REF,
            observedAt));

    List<String> limitations = new ArrayList<>();

    // Focused deliverable & KPI / Provenance / Collector Status
    if (focusedDeliverable != null) {
      String unitIdStr = focusedDeliverable.path("id").asText("");
      UUID unitUuid = parseOptionalUuid(unitIdStr);
      long unitSubRev = focusedDeliverable.path("submissionRevision").asLong(0L);
      JsonNode currentPub = findCurrentPublication(focusedDeliverable);

      facts.add(fact("focused_deliverable_type", en ? "Focused Deliverable" : "Ấn phẩm đang xét", textOrNull(focusedDeliverable, "contentType"), null, EXEC_SOURCE_REF, observedAt));
      facts.add(fact("focused_deliverable_status", en ? "Deliverable Status" : "Trạng thái ấn phẩm", textOrNull(focusedDeliverable, "status"), null, EXEC_SOURCE_REF, observedAt));
      facts.add(fact("focused_deliverable_submission_revision", en ? "Submission Revision" : "Phiên bản bài nộp", String.valueOf(unitSubRev), null, EXEC_SOURCE_REF, observedAt));
      facts.add(fact("focused_publication_url", en ? "Publication URL" : "Link bài đăng chính thức", currentPub != null ? textOrNull(currentPub, "url") : null, null, EXEC_SOURCE_REF, observedAt));

      JsonNode measurement = findMeasurementForDeliverable(latestOutcome, unitIdStr, unitSubRev);
      Set<String> unavailableMetrics = new LinkedHashSet<>();
      if (measurement != null && measurement.path("unavailableMetrics").isArray()) {
        measurement.path("unavailableMetrics").forEach(m -> {
          if (m.isTextual()) unavailableMetrics.add(m.asText());
        });
      }

      for (String kpi : KPI_NAMES) {
        String valueStr = null;
        // CRITICAL: preserve 0 as "0" and missing/unavailable as null (never convert missing to 0)
        if (measurement != null && !unavailableMetrics.contains(kpi)) {
          JsonNode valNode = measurement.path(kpi);
          if (valNode.isIntegralNumber() && valNode.canConvertToLong()) {
            valueStr = String.valueOf(valNode.longValue());
          }
        }
        facts.add(fact("kpi_" + kpi, kpiLabel(kpi, en), valueStr, null, EXEC_SOURCE_REF, observedAt));
      }

      facts.add(
          fact(
              "kpi_unavailable_metrics",
              en ? "Unavailable / Missing Metrics" : "Chỉ số không cung cấp / thiếu",
              unavailableMetrics.isEmpty() ? (measurement != null ? "NONE" : null) : String.join(", ", unavailableMetrics),
              null,
              EXEC_SOURCE_REF,
              observedAt));

      String overallSource =
          latestOutcome != null
              ? textOrNull(latestOutcome.path("calculation"), "metricSource")
              : null;
      if (overallSource == null && latestOutcome != null) {
        overallSource = textOrNull(latestOutcome, "source");
      }
      facts.add(fact("outcome_metric_source", en ? "Outcome Metric Provenance" : "Nguồn số liệu kết quả", overallSource, null, EXEC_SOURCE_REF, observedAt));
      facts.add(fact("measurement_collection_id", en ? "Linked Collection ID" : "Mã bản thu thập gắn kết", measurement != null ? textOrNull(measurement, "collectionId") : null, null, EXEC_SOURCE_REF, observedAt));
      facts.add(fact("measurement_evidence_url", en ? "Measurement Evidence URL" : "Link bằng chứng số liệu", measurement != null ? textOrNull(measurement, "evidenceUrl") : null, null, EXEC_SOURCE_REF, observedAt));

      if (measurement != null && measurement.path("metricSources").isObject()) {
        List<String> perMetricSources = new ArrayList<>();
        for (String kpi : KPI_NAMES) {
          JsonNode src = measurement.path("metricSources").path(kpi);
          if (src.isTextual()) {
            perMetricSources.add(kpi + "=" + src.asText());
          }
        }
        if (!perMetricSources.isEmpty()) {
          facts.add(fact("per_metric_provenance", en ? "Per-Metric Provenance" : "Nguồn theo từng chỉ số", String.join(", ", perMetricSources), null, EXEC_SOURCE_REF, observedAt));
        }
      }

      // Inspect collector history for provenance & collector failure fallback
      if (unitUuid != null && currentPub != null) {
        collectLatestPostMetricObservation(
            collaborationId,
            unitUuid,
            textOrNull(currentPub, "id"),
            en,
            observedAt,
            facts,
            limitations);
      }
    }

    // Brand-only pre-computed financial & ROI facts (STRICTLY omitted for Creator!)
    if (isBrand && latestOutcome != null) {
      JsonNode payload = latestOutcome.path("payload");
      JsonNode calc = latestOutcome.path("calculation");
      String currency = payload.path("currency").asText("VND");
      boolean finConfirmed = payload.path("financialConfirmed").asBoolean(false);
      facts.add(fact("financial_confirmed", en ? "Financial Cost Confirmed" : "Đã xác nhận chi phí thực tế", String.valueOf(finConfirmed), null, EXEC_SOURCE_REF, observedAt));
      facts.add(fact("actual_cost", en ? "Actual Cost" : "Chi phí thực tế", decimalNodeOrNull(calc.path("actualCost")), currency, EXEC_SOURCE_REF, observedAt));
      facts.add(fact("reported_gmv", en ? "Reported GMV" : "GMV ghi nhận", decimalNodeOrNull(payload.path("gmv")), currency, EXEC_SOURCE_REF, observedAt));
      facts.add(fact("reported_revenue", en ? "Reported Net Revenue" : "Doanh thu thuần", decimalNodeOrNull(payload.path("revenue")), currency, EXEC_SOURCE_REF, observedAt));
      facts.add(fact("precomputed_roas", "ROAS", decimalNodeOrNull(calc.path("roas")), "RATIO", EXEC_SOURCE_REF, observedAt));
      facts.add(fact("precomputed_roi", "ROI", decimalNodeOrNull(calc.path("roi")), "RATIO", EXEC_SOURCE_REF, observedAt));
      facts.add(fact("precomputed_cpm", "CPM", decimalNodeOrNull(calc.path("cpm")), currency, EXEC_SOURCE_REF, observedAt));
      facts.add(fact("precomputed_cpe", "CPE", decimalNodeOrNull(calc.path("cpe")), currency, EXEC_SOURCE_REF, observedAt));
    }

    if ("DISPUTED".equals(paymentStatus) || openExitRequests > 0) {
      limitations.add(
          en
              ? "Dispute & issue policy: Copilot only explains current recorded statuses and available platform actions; it never adjudicates disputes."
              : "Chính sách khiếu nại & sự cố: Copilot chỉ giải thích trạng thái ghi nhận hiện tại và các thao tác hiện có trên hệ thống, không phân xử đúng/sai.");
    }
    limitations.add(
        en
            ? "Missing metrics remain NULL_UNAVAILABLE and are never treated as 0."
            : "Các chỉ số thiếu hoặc không cung cấp được giữ nguyên là chưa có dữ liệu (NULL_UNAVAILABLE), không bao giờ quy về 0.");
    limitations.add(
        en
            ? "Read-only scope: Copilot does not calculate custom ROI/KPIs, approve content, accept outcomes, or process payments."
            : "Phạm vi chỉ đọc: Copilot không tự tính lại ROI/KPI, không duyệt nội dung, không nghiệm thu kết quả và không xử lý thanh toán.");

    return CopilotEvidence.available(
        context,
        intent,
        facts,
        limitations,
        defaultActions(context, campaignId),
        observedAt);
  }

  private void collectLatestPostMetricObservation(
      UUID collaborationId,
      UUID deliverableId,
      String publicationId,
      boolean en,
      String observedAt,
      List<CopilotFactDto> facts,
      List<String> limitations) {
    try {
      JsonNode history = postMetricCollections.history(collaborationId, deliverableId);
      if (history == null || !history.isArray()) return;
      JsonNode latestForPub = null;
      for (JsonNode row : history) {
        if (publicationId == null || publicationId.equals(row.path("publicationId").asText(""))) {
          latestForPub = row;
          break;
        }
      }
      if (latestForPub == null) {
        facts.add(fact("collector_latest_status", en ? "Auto-Collector Status" : "Trạng thái thu thập tự động", "NOT_REQUESTED", null, COLLECTOR_SOURCE_REF, observedAt));
        return;
      }
      String colStatus = textOrNull(latestForPub, "status");
      String errCode =
          textOrNull(latestForPub, "upstreamErrorCode") != null
              ? textOrNull(latestForPub, "upstreamErrorCode")
              : textOrNull(latestForPub, "errorCode");
      facts.add(fact("collector_latest_status", en ? "Auto-Collector Status" : "Trạng thái thu thập tự động", colStatus, null, COLLECTOR_SOURCE_REF, observedAt));
      facts.add(fact("collector_latest_id", en ? "Latest Collector Observation ID" : "Mã lần thu thập gần nhất", textOrNull(latestForPub, "id"), null, COLLECTOR_SOURCE_REF, observedAt));
      facts.add(fact("collector_collected_at", en ? "Collector Timestamp" : "Thời điểm thu thập tự động", textOrNull(latestForPub, "collectedAt"), null, COLLECTOR_SOURCE_REF, observedAt));
      if (errCode != null) {
        facts.add(fact("collector_latest_error_code", en ? "Collector Error Code" : "Mã lỗi thu thập tự động", errCode, null, COLLECTOR_SOURCE_REF, observedAt));
      }
      if ("FAILED".equals(colStatus)) {
        limitations.add(
            en
                ? "Automatic post metric collector failed (" + (errCode != null ? errCode : "CRAWLER_UNAVAILABLE") + "). Fallback: enter KPIs manually with SELF_REPORTED / BRAND_EXTERNAL_REPORTED provenance and optional evidence link."
                : "Bộ thu thập chỉ số tự động gặp lỗi (" + (errCode != null ? errCode : "CRAWLER_UNAVAILABLE") + "). Hướng xử lý dự phòng: nhập kết quả thủ công với nguồn tự khai báo (SELF_REPORTED / BRAND_EXTERNAL_REPORTED) kèm link bằng chứng.");
      }
    } catch (RuntimeException ex) {
      facts.add(fact("collector_latest_status", en ? "Auto-Collector Status" : "Trạng thái thu thập tự động", "HISTORY_UNAVAILABLE", null, COLLECTOR_SOURCE_REF, observedAt));
      limitations.add(
          en
              ? "Collector history could not be loaded; existing outcome records remain intact and manual KPI entry is available as fallback."
              : "Không tải được lịch sử bộ thu thập tự động; dữ liệu kết quả đã lưu vẫn an toàn và có thể dùng phương án nhập kết quả thủ công.");
    }
  }

  private CopilotEvidence collectCampaignReportEvidence(
      AuthorizedCopilotContext context, CopilotIntent intent) {
    String observedAt = Instant.now(clock).toString();
    boolean en = "en".equals(context.locale());
    UUID campaignId = context.campaignId();

    HistoryDtos.Detail detail =
        campaignHistoryService.detail(
            campaignId, SecurityContextHolder.getContext().getAuthentication());
    if (detail == null || detail.report() == null) {
      return CopilotEvidence.unavailable(
          context,
          intent,
          "CAMPAIGN_REPORT_UNAVAILABLE",
          List.of(
              en
                  ? "Campaign performance report is currently unavailable."
                  : "Báo cáo hiệu quả chiến dịch hiện không khả dụng."),
          defaultActions(context, campaignId),
          observedAt);
    }

    HistoryDtos.Report report = detail.report();
    List<CopilotFactDto> facts = new ArrayList<>();
    facts.add(fact("campaign_name", en ? "Campaign Name" : "Tên chiến dịch", detail.currentCampaign() != null ? detail.currentCampaign().name() : null, null, REPORT_SOURCE_REF, observedAt));
    facts.add(fact("report_metric_source", en ? "Report Metric Provenance" : "Nguồn số liệu báo cáo", report.metricSource(), null, REPORT_SOURCE_REF, observedAt));
    facts.add(fact("completed_collaborations", en ? "Completed Collaborations" : "Hợp tác đã hoàn tất", String.valueOf(report.completedCount()), null, REPORT_SOURCE_REF, observedAt));
    facts.add(fact("eligible_collaborations", en ? "Eligible Accepted Collaborations" : "Hợp tác đủ điều kiện tổng hợp", String.valueOf(report.eligibleCount()), null, REPORT_SOURCE_REF, observedAt));
    facts.add(fact("unfinished_collaborations", en ? "Unfinished Collaborations" : "Hợp tác chưa hoàn tất", String.valueOf(report.unfinishedCount()), null, REPORT_SOURCE_REF, observedAt));

    Map<String, HistoryDtos.Metric> reportMetrics = report.metrics() != null ? report.metrics() : Map.of();
    for (String key : List.of("views", "likes", "comments", "shares", "clicks", "actualCost", "gmv", "revenue", "roas", "roi", "cpm", "cpe")) {
      HistoryDtos.Metric m = reportMetrics.get(key);
      // Never synthesize 0 when metric is UNAVAILABLE or null
      String val =
          (m != null && "AVAILABLE".equals(m.availability()) && m.value() != null)
              ? m.value().stripTrailingZeros().toPlainString()
              : null;
      String unit = m != null ? m.unit() : null;
      facts.add(fact("report_" + key, kpiLabel(key, en), val, unit, REPORT_SOURCE_REF, observedAt));
    }

    List<String> limitations = new ArrayList<>();
    if (report.missingSourceCollaborationIds() != null && !report.missingSourceCollaborationIds().isEmpty()) {
      limitations.add(
          en
              ? report.missingSourceCollaborationIds().size() + " completed collaboration(s) lack accepted outcome & final review references."
              : "Có " + report.missingSourceCollaborationIds().size() + " hợp tác hoàn tất chưa đủ dữ liệu nghiệm thu và đánh giá cuối tham chiếu.");
    }
    limitations.add(
        en
            ? "Unavailable metrics are kept as NULL_UNAVAILABLE and never assumed to be 0; Copilot reads pre-computed service values without recalculating ROI/KPIs."
            : "Các chỉ số thiếu được giữ nguyên là NULL_UNAVAILABLE (không quy về 0); Copilot chỉ đọc giá trị đã tính từ hệ thống, không tự tính lại ROI/KPI.");

    return CopilotEvidence.available(
        context,
        intent,
        facts,
        limitations,
        defaultActions(context, campaignId),
        observedAt);
  }

  @Override
  public CopilotPromptContext buildPromptContext(
      CopilotEvidence evidence,
      String sanitizedQuestion,
      List<CopilotConversationTurn> boundedConversation) {
    String instructions =
        """
        Domain: COLLABORATION_PERFORMANCE (WF-03 Collaboration Execution, Provenance, Acceptance & Report).
        Rules you MUST follow strictly:
        1. Explain deliverable progress, submission/execution revisions, KPIs, publication URLs, metric provenance (PUBLIC_POST_CRAWL, SELF_REPORTED, BRAND_EXTERNAL_REPORTED, MIXED), acceptance status, and next available workflow actions using ONLY AUTHORIZED STRUCTURED FACTS.
        2. NEVER convert NULL_UNAVAILABLE or missing metrics into 0; clearly distinguish a real recorded 0 from NULL_UNAVAILABLE.
        3. NEVER calculate or invent ROI, ROAS, CPM, CPE, or KPI totals yourself — cite only pre-computed facts if present.
        4. NEVER claim to approve deliverables, accept outcomes, or trigger payments.
        5. For disputes, payment issues, or termination requests: strictly state the recorded status and available UI actions without taking sides or adjudicating the dispute.
        """;
    return new CopilotPromptContext(
        instructions,
        sanitizedQuestion,
        evidence.context().locale(),
        evidence.facts(),
        evidence.limitations(),
        boundedConversation);
  }

  @Override
  public CopilotChatResponse buildFallback(
      String requestId,
      CopilotEvidence evidence,
      String sanitizedQuestion) {
    boolean en = "en".equals(evidence.context().locale());
    if (!evidence.available()) {
      String msg =
          en
              ? "Collaboration & performance data is currently unavailable."
              : "Dữ liệu hợp tác và hiệu quả hiện không khả dụng.";
      return new CopilotChatResponse(
          requestId,
          evidence.context().contextKey(),
          domain().name(),
          CopilotMode.UNAVAILABLE,
          CopilotStatus.UNAVAILABLE,
          msg,
          List.of(CopilotSectionDto.warning(en ? "Unavailable" : "Không khả dụng", evidence.limitations())),
          List.of(),
          evidence.limitations(),
          en ? metadata().suggestedQuestionsEn() : metadata().suggestedQuestionsVi(),
          evidence.allowedActions(),
          evidence.asOf());
    }

    if ("CAMPAIGN_REPORT".equals(evidence.context().entityType())) {
      String completed = findValue(evidence.facts(), "completed_collaborations", "0");
      String eligible = findValue(evidence.facts(), "eligible_collaborations", "0");
      String views = findValue(evidence.facts(), "report_views", en ? "Not available" : "Chưa có dữ liệu");
      String src = findValue(evidence.facts(), "report_metric_source", en ? "Not available" : "Chưa xác định");
      String answer =
          en
              ? String.format(
                  "Campaign report summary: %s completed collaboration(s) (%s eligible), recorded views: %s, provenance: %s.",
                  completed, eligible, views, src)
              : String.format(
                  "Tổng hợp báo cáo chiến dịch: %s hợp tác hoàn tất (%s đủ điều kiện tổng hợp), lượt xem ghi nhận: %s, nguồn số liệu: %s.",
                  completed, eligible, views, src);
      return new CopilotChatResponse(
          requestId,
          evidence.context().contextKey(),
          domain().name(),
          CopilotMode.DETERMINISTIC,
          CopilotStatus.SUCCESS,
          answer,
          List.of(
              CopilotSectionDto.facts(
                  en ? "Campaign Report Facts" : "Số liệu báo cáo chiến dịch",
                  List.of("completed_collaborations", "eligible_collaborations", "report_views", "report_roas", "report_roi", "report_metric_source"))),
          evidence.facts(),
          evidence.limitations(),
          en ? metadata().suggestedQuestionsEn() : metadata().suggestedQuestionsVi(),
          evidence.allowedActions(),
          evidence.asOf());
    }

    String status = findValue(evidence.facts(), "collaboration_status", "UNKNOWN");
    String rev = findValue(evidence.facts(), "execution_revision", "0");
    String approved = findValue(evidence.facts(), "deliverables_approved", "0");
    String total = findValue(evidence.facts(), "deliverables_total", "0");
    String published = findValue(evidence.facts(), "deliverables_published", "0");
    String acceptance = findValue(evidence.facts(), "acceptance_status", "NO_OUTCOME_RECORDED");
    String metricSource = findValue(evidence.facts(), "outcome_metric_source", en ? "Not recorded yet" : "Chưa ghi nhận");
    String collectorStatus = findValue(evidence.facts(), "collector_latest_status", "NOT_REQUESTED");
    String paymentStatus = findValue(evidence.facts(), "payment_status", "PENDING");

    StringBuilder summary = new StringBuilder();
    if (en) {
      summary.append(
          String.format(
              "Collaboration status: %s (revision %s). Deliverables approved: %s/%s, published: %s/%s. Acceptance: %s (metric source: %s, payment: %s).",
              status, rev, approved, total, published, total, acceptance, metricSource, paymentStatus));
      if ("FAILED".equals(collectorStatus) || "HISTORY_UNAVAILABLE".equals(collectorStatus)) {
        summary.append(" Auto-collector encountered an error; you can record KPIs manually with self-reported provenance.");
      }
      if ("DISPUTED".equals(paymentStatus)) {
        summary.append(" Payment is marked DISPUTED; review the recorded dispute notes and available confirmation/report actions (Copilot does not adjudicate disputes).");
      }
    } else {
      summary.append(
          String.format(
              "Trạng thái hợp tác: %s (phiên bản thực thi %s). Ấn phẩm đã duyệt: %s/%s, đã gắn link đăng: %s/%s. Nghiệm thu: %s (nguồn số liệu: %s, thanh toán: %s).",
              status, rev, approved, total, published, total, acceptance, metricSource, paymentStatus));
      if ("FAILED".equals(collectorStatus) || "HISTORY_UNAVAILABLE".equals(collectorStatus)) {
        summary.append(" Bộ thu thập tự động đang gặp lỗi; bạn vẫn có thể nhập kết quả thủ công với nguồn tự khai báo.");
      }
      if ("DISPUTED".equals(paymentStatus)) {
        summary.append(" Thanh toán đang ở trạng thái KHIẾU NẠI (DISPUTED); vui lòng kiểm tra ghi chú đối soát và sử dụng thao tác xác nhận/báo cáo hiện có (Copilot không phân xử tranh chấp).");
      }
    }

    List<String> primaryFactIds = new ArrayList<>(
        List.of(
            "collaboration_status",
            "execution_revision",
            "deliverables_approved",
            "deliverables_published",
            "acceptance_status",
            "outcome_metric_source",
            "payment_status"));
    for (String kpiId : List.of("kpi_views", "kpi_likes", "kpi_comments", "kpi_shares", "kpi_clicks", "kpi_unavailable_metrics")) {
      if (hasFact(evidence.facts(), kpiId)) {
        primaryFactIds.add(kpiId);
      }
    }

    List<CopilotSectionDto> sections = new ArrayList<>();
    sections.add(
        CopilotSectionDto.facts(
            en ? "Collaboration & KPI Snapshot" : "Thông tin hợp tác & KPI xác thực",
            primaryFactIds));
    if (!evidence.limitations().isEmpty()) {
      sections.add(
          CopilotSectionDto.list(
              en ? "Notes & Scope Boundaries" : "Lưu ý & Giới hạn phạm vi",
              evidence.limitations()));
    }

    return new CopilotChatResponse(
        requestId,
        evidence.context().contextKey(),
        domain().name(),
        CopilotMode.DETERMINISTIC,
        CopilotStatus.SUCCESS,
        summary.toString(),
        List.copyOf(sections),
        evidence.facts(),
        evidence.limitations(),
        en ? metadata().suggestedQuestionsEn() : metadata().suggestedQuestionsVi(),
        evidence.allowedActions(),
        evidence.asOf());
  }

  private List<CopilotActionDto> defaultActions(AuthorizedCopilotContext context, UUID campaignId) {
    boolean en = "en".equals(context.locale());
    UUID effectiveCampaignId = campaignId != null ? campaignId : context.campaignId();
    if (context.actor().isCreator()) {
      return List.of(
          new CopilotActionDto(
              "OPEN_CREATOR_PORTAL",
              en ? "Open Creator Workspace" : "Mở không gian làm việc Creator",
              "/creator"));
    }
    List<CopilotActionDto> actions = new ArrayList<>();
    String collabPath =
        effectiveCampaignId != null
            ? "/collaboration?campaignId=" + effectiveCampaignId
            : "/collaboration";
    String perfPath =
        effectiveCampaignId != null
            ? "/performance?campaignId=" + effectiveCampaignId
            : "/performance";
    actions.add(
        new CopilotActionDto(
            "OPEN_COLLABORATIONS",
            en ? "View Collaborations" : "Xem danh sách hợp tác",
            collabPath));
    actions.add(
        new CopilotActionDto(
            "OPEN_PERFORMANCE",
            en ? "View Performance & ROI Report" : "Xem báo cáo hiệu quả & ROI",
            perfPath));
    return List.copyOf(actions);
  }

  private static JsonNode findCurrentPublication(JsonNode deliverable) {
    long subRev = deliverable.path("submissionRevision").asLong(-1L);
    JsonNode pubs = deliverable.path("publications");
    if (!pubs.isArray()) return null;
    for (JsonNode pub : pubs) {
      if (pub.path("submissionRevision").asLong(-2L) == subRev) {
        return pub;
      }
    }
    return null;
  }

  private static JsonNode findMeasurementForDeliverable(
      JsonNode outcomeRevision, String deliverableId, long submissionRevision) {
    if (outcomeRevision == null) return null;
    JsonNode posts = outcomeRevision.path("payload").path("posts");
    if (!posts.isArray()) return null;
    for (JsonNode post : posts) {
      if (deliverableId.equals(post.path("deliverableId").asText(""))
          && post.path("submissionRevision").asLong(-1L) == submissionRevision) {
        return post;
      }
    }
    return null;
  }

  private static String textOrNull(JsonNode node, String field) {
    if (node == null || !node.isObject()) return null;
    JsonNode val = node.path(field);
    if (val.isMissingNode() || val.isNull()) return null;
    String text = val.asText();
    return text == null || text.isBlank() ? null : text;
  }

  private static String decimalNodeOrNull(JsonNode node) {
    if (node == null || node.isMissingNode() || node.isNull() || !node.isNumber()) {
      return null;
    }
    BigDecimal dec = node.decimalValue();
    return dec.stripTrailingZeros().toPlainString();
  }

  private static UUID parseOptionalUuid(String raw) {
    if (raw == null || raw.isBlank()) return null;
    try {
      return UUID.fromString(raw.trim());
    } catch (IllegalArgumentException ex) {
      return null;
    }
  }

  private static CopilotFactDto fact(
      String id, String label, String value, String unit, String sourceRef, String observedAt) {
    return new CopilotFactDto(id, label, value, unit, sourceRef, observedAt);
  }

  private static boolean hasFact(List<CopilotFactDto> facts, String id) {
    return facts.stream().anyMatch(f -> id.equals(f.id()));
  }

  private static String findValue(List<CopilotFactDto> facts, String id, String fallback) {
    for (CopilotFactDto f : facts) {
      if (id.equals(f.id()) && f.value() != null && !f.value().isBlank()) {
        return f.value();
      }
    }
    return fallback;
  }

  private static String kpiLabel(String key, boolean en) {
    return switch (key) {
      case "views" -> en ? "Views" : "Lượt xem";
      case "clicks" -> en ? "Clicks" : "Lượt nhấp";
      case "likes" -> en ? "Likes" : "Lượt thích";
      case "comments" -> en ? "Comments" : "Bình luận";
      case "shares" -> en ? "Shares" : "Chia sẻ";
      case "actualCost" -> en ? "Actual Cost" : "Chi phí thực tế";
      case "gmv" -> "GMV";
      case "revenue" -> en ? "Net Revenue" : "Doanh thu thuần";
      case "roas" -> "ROAS";
      case "roi" -> "ROI";
      case "cpm" -> "CPM";
      case "cpe" -> "CPE";
      default -> key;
    };
  }
}

