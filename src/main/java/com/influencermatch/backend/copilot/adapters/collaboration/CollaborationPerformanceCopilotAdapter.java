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
 * <p>Read-only user-facing assistant grounded strictly in authorized services:
 * <ul>
 *   <li>{@link CollaborationExecution#read(UUID)} (enforces Brand/Creator RBAC and strips Brand-private financials for Creators)
 *   <li>{@link PostMetricCollections#history(UUID, UUID)} (exposes collector provenance, errors, and fallback guidance)
 *   <li>{@link CampaignHistoryService#detail(UUID, org.springframework.security.core.Authentication)} (Brand campaign report view)
 * </ul>
 * Uses everyday business language for Brands and Creators without exposing internal developer tokens.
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
        "Hợp tác & Hiệu quả Nghiệm thu",
        "Collaboration & Performance",
        "Giải thích dễ hiểu về tiến độ ấn phẩm, chỉ số bài đăng, nguồn lấy số liệu, trạng thái nghiệm thu và bước cần làm tiếp theo.",
        "Clear guidance on deliverable progress, post metrics, data sources, acceptance status, and your next steps.",
        List.of(
            "Tiến độ các ấn phẩm và trạng thái nghiệm thu hiện tại ra sao?",
            "Số liệu bài đăng được lấy từ đâu và còn mục nào chưa có?",
            "Hiện có vấn đề gì phát sinh hoặc bước nào tôi cần làm tiếp theo?"),
        List.of(
            "What is the current deliverable progress and acceptance status?",
            "Where do the post metrics come from and which items are still missing?",
            "Are there any open issues or next steps I should take?"));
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
    if (containsAny(q, "kpi", "metric", "chỉ số", "số liệu", "view", "like", "comment", "share", "click", "nguồn",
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
                  ? "Collaboration information is temporarily unavailable. Please try again in a moment."
                  : "Thông tin hợp tác hiện tạm thời chưa tải được. Bạn vui lòng thử lại sau ít giây."),
          defaultActions(context, null),
          observedAt);
    }

    UUID campaignId = parseOptionalUuid(snapshot.path("campaignId").asText(null));
    String rawStatus = textOrNull(snapshot, "status");
    long executionRevision = snapshot.path("executionRevision").asLong(0L);
    String rawPaymentStatus = textOrNull(snapshot, "paymentStatus");
    String rawManagementMode = textOrNull(snapshot, "managementMode");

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
    facts.add(fact("collaboration_status", en ? "Collaboration status" : "Trạng thái hợp tác", friendlyCollabStatus(rawStatus, en), null, EXEC_SOURCE_REF, observedAt));
    facts.add(fact("execution_revision", en ? "Update version" : "Lần cập nhật tiến độ", String.valueOf(executionRevision), null, EXEC_SOURCE_REF, observedAt));
    facts.add(fact("management_mode", en ? "Working method" : "Hình thức phối hợp", friendlyManagementMode(rawManagementMode, en), null, EXEC_SOURCE_REF, observedAt));
    facts.add(fact("payment_status", en ? "Payment status" : "Trạng thái thanh toán", friendlyPaymentStatus(rawPaymentStatus, en), null, EXEC_SOURCE_REF, observedAt));
    facts.add(fact("deliverables_total", en ? "Total deliverables" : "Tổng số ấn phẩm", String.valueOf(totalDeliverables), en ? "items" : "ấn phẩm", EXEC_SOURCE_REF, observedAt));
    facts.add(fact("deliverables_approved", en ? "Approved deliverables" : "Ấn phẩm đã duyệt", String.valueOf(approvedCount), en ? "items" : "ấn phẩm", EXEC_SOURCE_REF, observedAt));
    facts.add(fact("deliverables_published", en ? "Published posts" : "Ấn phẩm đã gắn link đăng", String.valueOf(publishedCount), en ? "items" : "ấn phẩm", EXEC_SOURCE_REF, observedAt));
    facts.add(fact("deliverables_pending_review", en ? "Drafts awaiting approval" : "Bản nháp chờ duyệt", String.valueOf(submittedCount), en ? "items" : "ấn phẩm", EXEC_SOURCE_REF, observedAt));
    facts.add(fact("deliverables_changes_requested", en ? "Needs revision" : "Ấn phẩm cần chỉnh sửa", String.valueOf(changesRequestedCount), en ? "items" : "ấn phẩm", EXEC_SOURCE_REF, observedAt));
    if (openExitRequests > 0) {
      facts.add(fact("open_exit_requests", en ? "Open early-ending requests" : "Yêu cầu dừng hợp tác đang chờ xử lý", String.valueOf(openExitRequests), null, EXEC_SOURCE_REF, observedAt));
    }
    if (unacknowledgedEarlyPubCount > 0) {
      facts.add(fact("unacknowledged_early_publications", en ? "Early posts awaiting confirmation" : "Bài đăng sớm chờ xác nhận", String.valueOf(unacknowledgedEarlyPubCount), null, EXEC_SOURCE_REF, observedAt));
    }

    String friendlyAcceptance =
        activeAcceptance != null
            ? (en ? "Accepted" : "Đã nghiệm thu")
            : (latestOutcome != null
                ? (en ? "Results submitted, awaiting brand acceptance" : "Đã gửi kết quả, chờ Thương hiệu nghiệm thu")
                : (en ? "Results not submitted yet" : "Chưa gửi số liệu kết quả"));
    facts.add(fact("acceptance_status", en ? "Acceptance status" : "Trạng thái nghiệm thu", friendlyAcceptance, null, EXEC_SOURCE_REF, observedAt));
    if (activeAcceptance != null && activeAcceptance.path("outcomeRevision").canConvertToLong()) {
      facts.add(
          fact(
              "accepted_outcome_revision",
              en ? "Accepted result version" : "Bản kết quả đã nghiệm thu",
              String.valueOf(activeAcceptance.path("outcomeRevision").asLong()),
              null,
              EXEC_SOURCE_REF,
              observedAt));
    }
    if (latestOutcomeRevision != null) {
      facts.add(
          fact(
              "latest_outcome_revision",
              en ? "Latest result version" : "Bản kết quả mới nhất",
              String.valueOf(latestOutcomeRevision),
              null,
              EXEC_SOURCE_REF,
              observedAt));
    }

    List<String> limitations = new ArrayList<>();
    JsonNode focusedPub = null;
    JsonNode focusedMeasurement = null;
    String rawFocusedUnitStatus = null;

    if (focusedDeliverable != null) {
      String unitIdStr = focusedDeliverable.path("id").asText("");
      UUID unitUuid = parseOptionalUuid(unitIdStr);
      long unitSubRev = focusedDeliverable.path("submissionRevision").asLong(0L);
      rawFocusedUnitStatus = textOrNull(focusedDeliverable, "status");
      focusedPub = findCurrentPublication(focusedDeliverable);

      facts.add(fact("focused_deliverable_type", en ? "Current deliverable" : "Ấn phẩm đang xem", textOrNull(focusedDeliverable, "contentType"), null, EXEC_SOURCE_REF, observedAt));
      facts.add(fact("focused_deliverable_status", en ? "Deliverable status" : "Trạng thái ấn phẩm", friendlyDeliverableStatus(rawFocusedUnitStatus, en), null, EXEC_SOURCE_REF, observedAt));
      if (unitSubRev > 0) {
        facts.add(fact("focused_deliverable_submission_revision", en ? "Draft submission round" : "Lần nộp bản nháp", String.valueOf(unitSubRev), null, EXEC_SOURCE_REF, observedAt));
      }
      facts.add(fact("focused_publication_url", en ? "Published post link" : "Link bài đăng chính thức", focusedPub != null ? textOrNull(focusedPub, "url") : null, null, EXEC_SOURCE_REF, observedAt));

      focusedMeasurement = findMeasurementForDeliverable(latestOutcome, unitIdStr, unitSubRev);
      Set<String> unavailableMetrics = new LinkedHashSet<>();
      if (focusedMeasurement != null && focusedMeasurement.path("unavailableMetrics").isArray()) {
        focusedMeasurement.path("unavailableMetrics").forEach(m -> {
          if (m.isTextual()) unavailableMetrics.add(m.asText());
        });
      }

      for (String kpi : KPI_NAMES) {
        String valueStr = null;
        // Preserve real 0 as "0" and missing/unavailable as null (never convert missing to 0)
        if (focusedMeasurement != null && !unavailableMetrics.contains(kpi)) {
          JsonNode valNode = focusedMeasurement.path(kpi);
          if (valNode.isIntegralNumber() && valNode.canConvertToLong()) {
            valueStr = String.valueOf(valNode.longValue());
          }
        }
        facts.add(fact("kpi_" + kpi, kpiLabel(kpi, en), valueStr, "COUNT", EXEC_SOURCE_REF, observedAt));
      }

      String unavailableSummary = null;
      if (focusedMeasurement != null) {
        if (unavailableMetrics.isEmpty()) {
          unavailableSummary = en ? "None — all metrics provided" : "Không có — đã điền đủ chỉ số";
        } else {
          List<String> translated = unavailableMetrics.stream().map(m -> kpiLabel(m, en)).toList();
          unavailableSummary = String.join(", ", translated);
        }
      }
      facts.add(fact("kpi_unavailable_metrics", en ? "Metrics not provided by platform" : "Chỉ số nền tảng không cung cấp", unavailableSummary, null, EXEC_SOURCE_REF, observedAt));

      String rawOverallSource =
          latestOutcome != null
              ? textOrNull(latestOutcome.path("calculation"), "metricSource")
              : null;
      if (rawOverallSource == null && latestOutcome != null) {
        rawOverallSource = textOrNull(latestOutcome, "source");
      }
      String friendlySource =
          rawOverallSource != null
              ? friendlyMetricSource(rawOverallSource, en)
              : (focusedPub == null
                  ? (en ? "Not available yet (post link not added)" : "Chưa có (chưa gắn link bài đăng)")
                  : (en ? "Not submitted yet" : "Chưa gửi số liệu kết quả"));
      facts.add(fact("outcome_metric_source", en ? "Metrics data source" : "Nguồn số liệu kết quả", friendlySource, null, EXEC_SOURCE_REF, observedAt));

      if (focusedMeasurement != null && textOrNull(focusedMeasurement, "collectionId") != null) {
        facts.add(fact("measurement_collection_id", en ? "Verified auto-collection record" : "Bản ghi thu thập tự động", textOrNull(focusedMeasurement, "collectionId"), null, EXEC_SOURCE_REF, observedAt));
      }
      if (focusedMeasurement != null && textOrNull(focusedMeasurement, "evidenceUrl") != null) {
        facts.add(fact("measurement_evidence_url", en ? "Supporting evidence link" : "Link ảnh/tài liệu bằng chứng", textOrNull(focusedMeasurement, "evidenceUrl"), null, EXEC_SOURCE_REF, observedAt));
      }

      if (focusedMeasurement != null && focusedMeasurement.path("metricSources").isObject()) {
        List<String> perMetricSources = new ArrayList<>();
        for (String kpi : KPI_NAMES) {
          JsonNode src = focusedMeasurement.path("metricSources").path(kpi);
          if (src.isTextual()) {
            perMetricSources.add(kpiLabel(kpi, en) + ": " + friendlyMetricSource(src.asText(), en).toLowerCase(Locale.ROOT));
          }
        }
        if (!perMetricSources.isEmpty()) {
          facts.add(fact("per_metric_provenance", en ? "Source by metric" : "Nguồn chi tiết từng chỉ số", String.join(" · ", perMetricSources), null, EXEC_SOURCE_REF, observedAt));
        }
      }

      if (unitUuid != null && focusedPub != null) {
        collectLatestPostMetricObservation(
            collaborationId,
            unitUuid,
            textOrNull(focusedPub, "id"),
            en,
            observedAt,
            facts,
            limitations);
      }
    }

    String nextStep =
        determineNextStepGuidance(
            rawStatus,
            rawFocusedUnitStatus,
            focusedPub != null,
            focusedMeasurement != null,
            activeAcceptance != null,
            isBrand,
            en);
    facts.add(fact("next_step_guidance", en ? "Recommended next step" : "Bước tiếp theo cần làm", nextStep, null, EXEC_SOURCE_REF, observedAt));

    // Brand-only pre-computed financial & ROI facts (STRICTLY omitted for Creator!)
    if (isBrand && latestOutcome != null) {
      JsonNode payload = latestOutcome.path("payload");
      JsonNode calc = latestOutcome.path("calculation");
      String currency = payload.path("currency").asText("VND");
      boolean finConfirmed = payload.path("financialConfirmed").asBoolean(false);
      facts.add(
          fact(
              "financial_confirmed",
              en ? "Actual cost confirmation" : "Xác nhận chi phí thực tế",
              finConfirmed ? (en ? "Confirmed" : "Đã xác nhận") : (en ? "Not confirmed yet" : "Chưa xác nhận"),
              null,
              EXEC_SOURCE_REF,
              observedAt));
      facts.add(fact("actual_cost", en ? "Actual cost" : "Chi phí thực tế", decimalNodeOrNull(calc.path("actualCost")), currency, EXEC_SOURCE_REF, observedAt));
      facts.add(fact("reported_gmv", en ? "Recorded order value (GMV)" : "Giá trị đơn hàng ghi nhận (GMV)", decimalNodeOrNull(payload.path("gmv")), currency, EXEC_SOURCE_REF, observedAt));
      facts.add(fact("reported_revenue", en ? "Net revenue" : "Doanh thu thuần", decimalNodeOrNull(payload.path("revenue")), currency, EXEC_SOURCE_REF, observedAt));
      facts.add(fact("precomputed_roas", "ROAS", decimalNodeOrNull(calc.path("roas")), "RATIO", EXEC_SOURCE_REF, observedAt));
      facts.add(fact("precomputed_roi", "ROI", decimalNodeOrNull(calc.path("roi")), "RATIO", EXEC_SOURCE_REF, observedAt));
      facts.add(fact("precomputed_cpm", "CPM", decimalNodeOrNull(calc.path("cpm")), currency, EXEC_SOURCE_REF, observedAt));
      facts.add(fact("precomputed_cpe", "CPE", decimalNodeOrNull(calc.path("cpe")), currency, EXEC_SOURCE_REF, observedAt));
    }

    if ("DISPUTED".equals(rawPaymentStatus) || openExitRequests > 0) {
      limitations.add(
          en
              ? "For payment reviews or early-ending requests, Match Assistant explains current status and available actions on screen, and does not judge or settle disputes."
              : "Với các vấn đề đối soát thanh toán hoặc yêu cầu dừng hợp tác, Trợ lý Match chỉ hướng dẫn trạng thái hiện tại và thao tác có sẵn trên màn hình, không phân xử đúng/sai.");
    }
    limitations.add(
        en
            ? "Unreported or unavailable metrics are left blank rather than counted as 0."
            : "Các chỉ số chưa gửi hoặc nền tảng không công khai được giữ trống, không tự tính thành 0.");
    limitations.add(
        en
            ? "Match Assistant is read-only: it does not approve drafts, accept results, recalculate ROI, or make payments."
            : "Trợ lý Match chỉ hỗ trợ tra cứu và giải thích: không tự duyệt bài, nghiệm thu, tự tính lại ROI hay thực hiện thanh toán.");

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
        facts.add(fact("collector_latest_status", en ? "Automatic post metric check" : "Lấy số liệu tự động từ bài đăng", en ? "Not run yet" : "Chưa chạy lấy số liệu tự động", null, COLLECTOR_SOURCE_REF, observedAt));
        return;
      }
      String colStatus = textOrNull(latestForPub, "status");
      String errCode =
          textOrNull(latestForPub, "upstreamErrorCode") != null
              ? textOrNull(latestForPub, "upstreamErrorCode")
              : textOrNull(latestForPub, "errorCode");
      facts.add(fact("collector_latest_status", en ? "Automatic post metric check" : "Lấy số liệu tự động từ bài đăng", friendlyCollectorStatus(colStatus, errCode, en), null, COLLECTOR_SOURCE_REF, observedAt));
      if (textOrNull(latestForPub, "collectedAt") != null) {
        facts.add(fact("collector_collected_at", en ? "Last auto-collected time" : "Thời điểm lấy số liệu gần nhất", textOrNull(latestForPub, "collectedAt"), null, COLLECTOR_SOURCE_REF, observedAt));
      }
      if (errCode != null) {
        facts.add(fact("collector_latest_error_code", en ? "Auto-collection note" : "Lý do chưa lấy được tự động", friendlyCollectorError(errCode, en), null, COLLECTOR_SOURCE_REF, observedAt));
      }
      if ("FAILED".equals(colStatus)) {
        String friendlyReason = friendlyCollectorError(errCode, en);
        limitations.add(
            en
                ? "Automatic metric collection could not finish (" + friendlyReason + "). You can still enter the numbers manually and attach a screenshot or proof link."
                : "Chưa lấy được số liệu tự động từ bài đăng (" + friendlyReason + "). Bạn hoàn toàn có thể nhập số liệu thủ công theo thực tế và đính kèm ảnh/link bằng chứng.");
      }
    } catch (RuntimeException ex) {
      facts.add(fact("collector_latest_status", en ? "Automatic post metric check" : "Lấy số liệu tự động từ bài đăng", en ? "Temporarily unavailable" : "Tạm thời chưa tải được lịch sử thu thập", null, COLLECTOR_SOURCE_REF, observedAt));
      limitations.add(
          en
              ? "Auto-collection history is temporarily unavailable; saved results remain safe and you can still enter metrics manually."
              : "Lịch sử lấy số liệu tự động tạm thời chưa tải được; các kết quả đã lưu vẫn an toàn và bạn vẫn có thể nhập số liệu thủ công.");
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
                  ? "The campaign performance report is temporarily unavailable."
                  : "Báo cáo hiệu quả chiến dịch hiện tạm thời chưa tải được."),
          defaultActions(context, campaignId),
          observedAt);
    }

    HistoryDtos.Report report = detail.report();
    List<CopilotFactDto> facts = new ArrayList<>();
    facts.add(fact("campaign_name", en ? "Campaign" : "Chiến dịch", detail.currentCampaign() != null ? detail.currentCampaign().name() : null, null, REPORT_SOURCE_REF, observedAt));
    facts.add(fact("report_metric_source", en ? "Data source" : "Nguồn tổng hợp số liệu", friendlyMetricSource(report.metricSource(), en), null, REPORT_SOURCE_REF, observedAt));
    facts.add(fact("completed_collaborations", en ? "Completed collaborations" : "Hợp tác đã hoàn tất", String.valueOf(report.completedCount()), en ? "collaborations" : "hợp tác", REPORT_SOURCE_REF, observedAt));
    facts.add(fact("eligible_collaborations", en ? "Included in report" : "Hợp tác đủ điều kiện đưa vào báo cáo", String.valueOf(report.eligibleCount()), en ? "collaborations" : "hợp tác", REPORT_SOURCE_REF, observedAt));
    facts.add(fact("unfinished_collaborations", en ? "In-progress collaborations" : "Hợp tác đang thực hiện", String.valueOf(report.unfinishedCount()), en ? "collaborations" : "hợp tác", REPORT_SOURCE_REF, observedAt));

    Map<String, HistoryDtos.Metric> reportMetrics = report.metrics() != null ? report.metrics() : Map.of();
    for (String key : List.of("views", "likes", "comments", "shares", "clicks", "actualCost", "gmv", "revenue", "roas", "roi", "cpm", "cpe")) {
      HistoryDtos.Metric m = reportMetrics.get(key);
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
              ? report.missingSourceCollaborationIds().size() + " completed collaboration(s) are still awaiting final acceptance or review before being included in totals."
              : "Còn " + report.missingSourceCollaborationIds().size() + " hợp tác cần hoàn tất nghiệm thu và đánh giá cuối trước khi được cộng vào báo cáo tổng.");
    }
    limitations.add(
        en
            ? "Unreported metrics remain blank rather than 0, and figures are taken directly from accepted campaign records."
            : "Các chỉ số chưa có dữ liệu được để trống (không tính là 0) và toàn bộ con số được lấy trực tiếp từ hồ sơ đã đối soát của chiến dịch.");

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
        You are Match Assistant helping non-technical Brand marketers and content Creators understand their collaboration progress and post results.
        Communication & accuracy rules you MUST follow:
        1. Speak in clear, friendly, natural everyday business language. NEVER use developer jargon, internal enum codes, database/service names, or English code tokens when replying in Vietnamese.
        2. STRICTLY FORBIDDEN words/tokens in your output: NEVER write "NULL_UNAVAILABLE", "PUBLIC_POST_CRAWL", "SELF_REPORTED", "BRAND_EXTERNAL_REPORTED", "MIXED", "IN_PROGRESS", "AWAITING_REVIEW", "PENDING_ACCEPTANCE", "NO_OUTCOME_RECORDED", "COLLECTION_TIMEOUT", "CRAWLER_UNAVAILABLE", "executionRevision", "submissionRevision", "collectionId", "WF-03", "Copilot", or "cooperation.*".
        3. In AUTHORIZED STRUCTURED FACTS, when a fact has value=NULL_UNAVAILABLE, that simply means the user has not submitted it yet or the social platform does not expose it publicly. Explain that naturally (for example: "chưa gắn link bài đăng", "chưa gửi số liệu kết quả", or "nền tảng không công khai chỉ số này").
        4. If the post link or results have NOT been submitted yet, do NOT mechanically list every empty metric field one by one. Instead, briefly explain why there are no performance numbers yet and guide the user with the recommended next step (next_step_guidance).
        5. In "sections" of type "FACTS", ONLY include 3 to 6 of the most helpful, user-relevant factIds (avoid listing internal IDs/versions or a wall of empty KPI fields when no results exist yet).
        6. NEVER treat missing metrics as 0 (distinguish a real 0 from missing data), NEVER invent or self-calculate ROI/ROAS/KPI totals, NEVER claim to approve drafts/accept results/pay, and for payment/termination issues ONLY explain current status and on-screen actions without judging who is right or wrong.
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
  public CopilotChatResponse verifyAnswer(CopilotChatResponse response, CopilotEvidence evidence) {
    if (response == null) return null;
    boolean en = "en".equals(evidence.context().locale());
    String cleanedAnswer = humanizeUserText(response.answer(), en);

    Set<String> hiddenInternalFactIds =
        Set.of(
            "execution_revision",
            "latest_outcome_revision",
            "accepted_outcome_revision",
            "focused_deliverable_submission_revision",
            "measurement_collection_id");

    boolean hasRecordedKpi =
        KPI_NAMES.stream().anyMatch(k -> findRawFactValue(evidence.facts(), "kpi_" + k) != null);

    List<CopilotSectionDto> cleanedSections = new ArrayList<>();
    if (response.sections() != null) {
      for (CopilotSectionDto s : response.sections()) {
        if ("FACTS".equalsIgnoreCase(s.type()) && s.factIds() != null) {
          List<String> filteredIds =
              s.factIds().stream()
                  .filter(id -> !hiddenInternalFactIds.contains(id))
                  .filter(id -> hasRecordedKpi || !id.startsWith("kpi_"))
                  .toList();
          if (!filteredIds.isEmpty()) {
            cleanedSections.add(
                CopilotSectionDto.facts(
                    s.title() != null ? humanizeUserText(s.title(), en) : (en ? "Current Summary" : "Thông tin hiện tại"),
                    filteredIds));
          }
          continue;
        }
        String title = s.title() != null ? humanizeUserText(s.title(), en) : null;
        String text = s.text() != null ? humanizeUserText(s.text(), en) : null;
        List<String> items =
            s.items() != null ? s.items().stream().map(i -> humanizeUserText(i, en)).toList() : null;
        List<String> cols =
            s.columns() != null ? s.columns().stream().map(c -> humanizeUserText(c, en)).toList() : null;
        List<List<String>> rows =
            s.rows() != null
                ? s.rows().stream()
                    .map(r -> r.stream().map(c -> humanizeUserText(c, en)).toList())
                    .toList()
                : null;
        cleanedSections.add(new CopilotSectionDto(s.type(), title, text, items, s.factIds(), cols, rows));
      }
    }

    if (cleanedSections.stream().noneMatch(s -> "FACTS".equalsIgnoreCase(s.type()))) {
      cleanedSections.add(
          CopilotSectionDto.facts(
              en ? "Current Summary" : "Thông tin hiện tại",
              selectUserFriendlyFactIds(evidence, hasRecordedKpi)));
    }

    List<String> cleanedLimitations =
        response.limitations() != null
            ? response.limitations().stream().map(l -> humanizeUserText(l, en)).toList()
            : List.of();
    List<String> cleanedQuestions =
        response.suggestedQuestions() != null
            ? response.suggestedQuestions().stream().map(q -> humanizeUserText(q, en)).toList()
            : List.of();

    return new CopilotChatResponse(
        response.requestId(),
        response.contextKey(),
        response.domain(),
        response.mode(),
        response.status(),
        cleanedAnswer,
        List.copyOf(cleanedSections),
        response.facts(),
        cleanedLimitations,
        cleanedQuestions,
        response.actions(),
        response.asOf());
  }

  private static List<String> selectUserFriendlyFactIds(
      CopilotEvidence evidence, boolean hasRecordedKpi) {
    if ("CAMPAIGN_REPORT".equals(evidence.context().entityType())) {
      return List.of(
          "completed_collaborations",
          "eligible_collaborations",
          "report_views",
          "report_roas",
          "report_roi",
          "report_metric_source");
    }
    List<String> ids = new ArrayList<>();
    for (String baseId :
        List.of(
            "collaboration_status",
            "focused_deliverable_status",
            "acceptance_status",
            "outcome_metric_source",
            "next_step_guidance")) {
      if (hasFact(evidence.facts(), baseId)) ids.add(baseId);
    }
    if (hasRecordedKpi) {
      for (String kpiId : List.of("kpi_views", "kpi_likes", "kpi_comments", "kpi_shares", "kpi_clicks", "kpi_unavailable_metrics")) {
        if (hasFact(evidence.facts(), kpiId)) ids.add(kpiId);
      }
    }
    return List.copyOf(ids);
  }

  static String humanizeUserText(String text, boolean en) {
    if (text == null || text.isBlank()) return text;
    String out =
        text.replaceAll("(?i)\\s*[\\(\\[]\\s*NULL_UNAVAILABLE\\s*[\\)\\]]", "")
            .replaceAll("(?i)\\bNULL_UNAVAILABLE\\b", en ? "not available yet" : "chưa có dữ liệu")
            .replaceAll("\\s*\\(WF-0\\d\\)", "")
            .replaceAll("(?i)\\bcooperation\\.[a-z_]+\\b", en ? "collaboration records" : "hồ sơ hợp tác")
            .replaceAll("(?i)\\bcampaign\\.history_report\\b", en ? "campaign report" : "báo cáo chiến dịch");
    if (en) {
      out =
          out.replaceAll("\\bPUBLIC_POST_CRAWL\\b", "auto-collected from public post")
              .replaceAll("\\bSELF_REPORTED\\b", "entered by creator")
              .replaceAll("\\bBRAND_EXTERNAL_REPORTED\\b", "recorded by brand")
              .replaceAll("\\bCOLLECTION_TIMEOUT\\b|\\bUPSTREAM_TIMEOUT\\b", "auto-collection timed out")
              .replaceAll("\\bCRAWLER_UNAVAILABLE\\b|\\bUPSTREAM_UNAVAILABLE\\b", "auto-collection temporarily busy")
              .replaceAll("\\bNO_OUTCOME_RECORDED\\b", "results not submitted yet")
              .replaceAll("\\bPENDING_ACCEPTANCE\\b", "awaiting brand acceptance")
              .replaceAll("\\bAWAITING_REVIEW\\b", "accepted and awaiting final review")
              .replaceAll("\\bIN_PROGRESS\\b", "in progress")
              .replaceAll("\\bDISPUTED\\b", "under payment review");
    } else {
      out =
          out.replaceAll("\\bPUBLIC_POST_CRAWL\\b", "lấy tự động từ bài đăng công khai")
              .replaceAll("\\bSELF_REPORTED\\b", "do Nhà sáng tạo tự kê khai")
              .replaceAll("\\bBRAND_EXTERNAL_REPORTED\\b", "do Thương hiệu ghi nhận")
              .replaceAll("\\bMIXED\\b", "kết hợp lấy tự động và nhập bổ sung")
              .replaceAll("\\bCOLLECTION_TIMEOUT\\b|\\bUPSTREAM_TIMEOUT\\b", "quá thời gian lấy số liệu tự động")
              .replaceAll("\\bCRAWLER_UNAVAILABLE\\b|\\bUPSTREAM_UNAVAILABLE\\b", "hệ thống lấy số liệu tự động tạm bận")
              .replaceAll("\\bNO_OUTCOME_RECORDED\\b", "chưa gửi số liệu kết quả")
              .replaceAll("\\bPENDING_ACCEPTANCE\\b", "đang chờ Thương hiệu nghiệm thu")
              .replaceAll("\\bAWAITING_REVIEW\\b", "đã nghiệm thu, chờ đánh giá cuối")
              .replaceAll("\\bIN_PROGRESS\\b", "đang thực hiện")
              .replaceAll("\\bDISPUTED\\b", "đang cần đối soát thanh toán");
    }
    return out.replaceAll("\\s{2,}", " ").replaceAll("\\s+([.,;:!?])", "$1").trim();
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
              ? "Collaboration and performance information is temporarily unavailable."
              : "Thông tin hợp tác và kết quả hiện tạm thời chưa tải được.";
      return new CopilotChatResponse(
          requestId,
          evidence.context().contextKey(),
          domain().name(),
          CopilotMode.UNAVAILABLE,
          CopilotStatus.UNAVAILABLE,
          msg,
          List.of(CopilotSectionDto.warning(en ? "Notice" : "Lưu ý", evidence.limitations())),
          List.of(),
          evidence.limitations(),
          en ? metadata().suggestedQuestionsEn() : metadata().suggestedQuestionsVi(),
          evidence.allowedActions(),
          evidence.asOf());
    }

    if ("CAMPAIGN_REPORT".equals(evidence.context().entityType())) {
      String completed = findValue(evidence.facts(), "completed_collaborations", "0");
      String eligible = findValue(evidence.facts(), "eligible_collaborations", "0");
      String views = findValue(evidence.facts(), "report_views", en ? "not available yet" : "chưa có dữ liệu");
      String src = findValue(evidence.facts(), "report_metric_source", en ? "not recorded yet" : "chưa ghi nhận");
      String answer =
          en
              ? String.format(
                  "This campaign currently has %s completed collaboration(s) (%s included in the report), total recorded views: %s, data source: %s.",
                  completed, eligible, views, src)
              : String.format(
                  "Chiến dịch hiện có %s hợp tác đã hoàn tất (%s hợp tác đủ điều kiện đưa vào báo cáo), tổng lượt xem ghi nhận: %s, nguồn số liệu: %s.",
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
                  en ? "Campaign Report Summary" : "Tóm tắt báo cáo chiến dịch",
                  selectUserFriendlyFactIds(evidence, true))),
          evidence.facts(),
          evidence.limitations(),
          en ? metadata().suggestedQuestionsEn() : metadata().suggestedQuestionsVi(),
          evidence.allowedActions(),
          evidence.asOf());
    }

    String status = findValue(evidence.facts(), "collaboration_status", en ? "In progress" : "Đang thực hiện");
    String approved = findValue(evidence.facts(), "deliverables_approved", "0");
    String total = findValue(evidence.facts(), "deliverables_total", "0");
    String published = findValue(evidence.facts(), "deliverables_published", "0");
    String acceptance = findValue(evidence.facts(), "acceptance_status", en ? "Results not submitted yet" : "Chưa gửi số liệu kết quả");
    String metricSource = findValue(evidence.facts(), "outcome_metric_source", en ? "Not submitted yet" : "Chưa gửi số liệu kết quả");
    String nextStep = findValue(evidence.facts(), "next_step_guidance", "");
    String paymentStatus = findValue(evidence.facts(), "payment_status", en ? "Waiting to process" : "Chưa thanh toán");
    String collectorNote = findRawFactValue(evidence.facts(), "collector_latest_error_code");
    boolean hasRecordedKpi =
        KPI_NAMES.stream().anyMatch(k -> findRawFactValue(evidence.facts(), "kpi_" + k) != null);

    StringBuilder summary = new StringBuilder();
    if (en) {
      summary.append(
          String.format(
              "Current collaboration status: %s (%s/%s deliverable(s) approved, %s/%s published). Acceptance: %s; data source: %s.",
              status, approved, total, published, total, acceptance, metricSource));
      if (!nextStep.isBlank()) {
        summary.append(" Next step: ").append(nextStep);
      }
      if (collectorNote != null) {
        summary.append(" Since automatic metric collection encountered an issue (").append(collectorNote)
            .append("), you can enter the metrics manually and attach a proof link.");
      }
      if (paymentStatus.toLowerCase(Locale.ROOT).contains("review")) {
        summary.append(" Payment is currently under review — please check the reconciliation note and use the confirmation actions on screen (Match Assistant does not judge disputes).");
      }
    } else {
      summary.append(
          String.format(
              "Hợp tác hiện đang ở trạng thái %s (%s/%s ấn phẩm đã được duyệt, %s/%s ấn phẩm đã gắn link bài đăng). Nghiệm thu: %s; nguồn số liệu: %s.",
              status.toLowerCase(Locale.ROOT), approved, total, published, total, acceptance.toLowerCase(Locale.ROOT), metricSource.toLowerCase(Locale.ROOT)));
      if (!nextStep.isBlank()) {
        summary.append(" Bước tiếp theo: ").append(nextStep);
      }
      if (collectorNote != null) {
        summary.append(" Do hệ thống lấy số liệu tự động tạm gián đoạn (").append(collectorNote.toLowerCase(Locale.ROOT))
            .append("), bạn vẫn có thể nhập số liệu thủ công theo thực tế kèm ảnh/link bằng chứng.");
      }
      if (paymentStatus.contains("đối soát")) {
        summary.append(" Khoản thanh toán đang cần đối soát — bạn vui lòng kiểm tra ghi chú thanh toán và dùng nút xác nhận trên màn hình (Trợ lý Match chỉ hướng dẫn thao tác, không phân xử tranh chấp).");
      }
    }

    List<CopilotSectionDto> sections = new ArrayList<>();
    sections.add(
        CopilotSectionDto.facts(
            en ? "Current Progress & Results" : "Tóm tắt tiến độ & kết quả",
            selectUserFriendlyFactIds(evidence, hasRecordedKpi)));
    if (!evidence.limitations().isEmpty()) {
      sections.add(
          CopilotSectionDto.list(
              en ? "Helpful Notes" : "Lưu ý khi xem số liệu",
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

  private static String determineNextStepGuidance(
      String collabStatus,
      String unitStatus,
      boolean hasPublication,
      boolean hasMeasurement,
      boolean hasAcceptance,
      boolean isBrand,
      boolean en) {
    String c = collabStatus == null ? "" : collabStatus.toUpperCase(Locale.ROOT);
    String u = unitStatus == null ? "" : unitStatus.toUpperCase(Locale.ROOT);
    if ("COMPLETED".equals(c)) {
      return en ? "This collaboration is completed." : "Hợp tác đã hoàn tất.";
    }
    if ("CANCELLED".equals(c) || "TERMINATED".equals(c)) {
      return en ? "This collaboration has ended; no further submission is needed." : "Hợp tác đã kết thúc, không cần nộp thêm nội dung.";
    }
    if ("PLANNED".equals(c)) {
      return isBrand
          ? (en ? "Complete contract signing and click 'Start collaboration' when the campaign is active." : "Hoàn tất ký hợp đồng và bấm 'Bắt đầu hợp tác' khi chiến dịch đã kích hoạt.")
          : (en ? "Confirm the collaboration terms/contract and wait for the brand to start the collaboration." : "Xác nhận điều khoản/hợp đồng và chờ Thương hiệu bắt đầu hợp tác.");
    }
    if ("AWAITING_REVIEW".equals(c) || hasAcceptance) {
      return isBrand
          ? (en ? "Results are accepted — submit your final creator review to complete the collaboration." : "Kết quả đã nghiệm thu — bạn có thể gửi đánh giá cuối để hoàn tất hợp tác.")
          : (en ? "Results have been accepted by the brand — waiting for the brand to finalize the collaboration." : "Kết quả đã được Thương hiệu nghiệm thu — đang chờ Thương hiệu hoàn tất hợp tác.");
    }
    if ("SUBMITTED".equals(u)) {
      return isBrand
          ? (en ? "Review the submitted draft and approve it or request edits." : "Kiểm tra bản nháp đã nộp để phê duyệt hoặc gửi góp ý chỉnh sửa.")
          : (en ? "Waiting for the brand to review and approve your submitted draft." : "Đang chờ Thương hiệu xem và phê duyệt bản nháp bạn đã nộp.");
    }
    if ("PENDING".equals(u) || "CHANGES_REQUESTED".equals(u)) {
      return isBrand
          ? (en ? "Waiting for the creator to submit the draft content." : "Đang chờ Nhà sáng tạo nộp bản nháp nội dung.")
          : (en ? "Upload or paste your draft link so the brand can review it." : "Nộp bản nháp nội dung để Thương hiệu kiểm tra và phê duyệt.");
    }
    if ("APPROVED".equals(u) && !hasPublication) {
      return isBrand
          ? (en ? "Draft is approved — waiting for the published post link and performance numbers." : "Bản nháp đã duyệt — chờ nộp link bài đăng chính thức và chuẩn bị số liệu kết quả.")
          : (en ? "Your draft is approved — publish the post, then click 'Submit link & prepare results' to auto-fill public metrics." : "Bản nháp đã được duyệt — hãy đăng bài rồi bấm 'Nộp link và chuẩn bị kết quả' để hệ thống tự lấy số liệu công khai.");
    }
    if ("APPROVED".equals(u) && hasPublication && !hasMeasurement) {
      return en
          ? "Post link is submitted — review the collected metrics, fill any missing fields, and save the results."
          : "Đã nộp link bài đăng — hãy kiểm tra số liệu, điền bổ sung mục còn trống và lưu kết quả.";
    }
    if (hasMeasurement && !hasAcceptance) {
      return isBrand
          ? (en ? "Confirm actual VND costs in the Finance tab, then click 'Accept' to approve the results." : "Xác nhận chi phí thực tế ở mục Tài chính rồi bấm 'Nghiệm thu' kết quả.")
          : (en ? "Results are saved — waiting for the brand to confirm finances and accept the outcome." : "Đã gửi số liệu kết quả — đang chờ Thương hiệu đối soát và nghiệm thu.");
    }
    return en ? "Check the deliverables list for any remaining items." : "Kiểm tra danh sách ấn phẩm để hoàn tất các mục còn lại.";
  }

  private static String friendlyCollabStatus(String raw, boolean en) {
    if (raw == null) return null;
    return switch (raw.toUpperCase(Locale.ROOT)) {
      case "PLANNED" -> en ? "Waiting to start" : "Chờ bắt đầu";
      case "IN_PROGRESS" -> en ? "In progress" : "Đang thực hiện";
      case "AWAITING_REVIEW" -> en ? "Accepted, awaiting final review" : "Đã nghiệm thu, chờ đánh giá cuối";
      case "COMPLETED" -> en ? "Completed" : "Đã hoàn tất";
      case "CANCELLED" -> en ? "Cancelled" : "Đã hủy";
      case "TERMINATED" -> en ? "Ended early" : "Đã dừng sớm";
      default -> raw;
    };
  }

  private static String friendlyDeliverableStatus(String raw, boolean en) {
    if (raw == null) return null;
    return switch (raw.toUpperCase(Locale.ROOT)) {
      case "PENDING" -> en ? "Waiting for draft" : "Chờ nộp bản nháp";
      case "SUBMITTED" -> en ? "Draft awaiting approval" : "Đã nộp nháp, chờ duyệt";
      case "CHANGES_REQUESTED" -> en ? "Needs revision" : "Cần chỉnh sửa theo góp ý";
      case "APPROVED" -> en ? "Approved" : "Đã duyệt nội dung";
      default -> raw;
    };
  }

  private static String friendlyManagementMode(String raw, boolean en) {
    if (raw == null) return null;
    return switch (raw.toUpperCase(Locale.ROOT)) {
      case "BRAND_MANAGED" -> en ? "Recorded directly by brand" : "Thương hiệu tự ghi nhận";
      case "CREATOR_COLLABORATIVE" -> en ? "Collaborating with creator" : "Phối hợp cùng Nhà sáng tạo";
      default -> raw;
    };
  }

  private static String friendlyPaymentStatus(String raw, boolean en) {
    if (raw == null) return null;
    return switch (raw.toUpperCase(Locale.ROOT)) {
      case "PENDING" -> en ? "Not paid yet" : "Chưa thanh toán";
      case "BRAND_REPORTED" -> en ? "Payment reported by brand" : "Thương hiệu đã báo chuyển khoản";
      case "PARTIALLY_PAID" -> en ? "Partially paid" : "Đã thanh toán một phần";
      case "PAID" -> en ? "Paid" : "Đã xác nhận thanh toán";
      case "DISPUTED" -> en ? "Payment under review" : "Đang cần đối soát thanh toán";
      case "FAILED" -> en ? "Payment unsuccessful" : "Thanh toán chưa thành công";
      case "REFUNDED" -> en ? "Refunded" : "Đã hoàn tiền";
      default -> raw;
    };
  }

  private static String friendlyMetricSource(String raw, boolean en) {
    if (raw == null || raw.isBlank()) return en ? "Not recorded yet" : "Chưa ghi nhận";
    return switch (raw.toUpperCase(Locale.ROOT)) {
      case "PUBLIC_POST_CRAWL" -> en ? "Auto-collected from public post" : "Lấy tự động từ bài đăng công khai";
      case "SELF_REPORTED" -> en ? "Entered by creator" : "Nhà sáng tạo tự kê khai";
      case "BRAND_EXTERNAL_REPORTED" -> en ? "Recorded by brand" : "Thương hiệu ghi nhận";
      case "MIXED" -> en ? "Auto-collected & manual supplement" : "Kết hợp lấy tự động & nhập bổ sung";
      case "LEGACY" -> en ? "Historical collaboration record" : "Dữ liệu hợp tác lịch sử";
      default -> raw;
    };
  }

  private static String friendlyCollectorStatus(String status, String errCode, boolean en) {
    if (status == null) return null;
    return switch (status.toUpperCase(Locale.ROOT)) {
      case "SUCCEEDED" -> en ? "Collected automatically" : "Đã lấy số liệu tự động";
      case "PENDING" -> en ? "Collecting metrics now" : "Đang lấy số liệu từ bài đăng";
      case "FAILED" -> errCode != null
          ? friendlyCollectorError(errCode, en)
          : (en ? "Could not collect automatically" : "Chưa lấy được số liệu tự động");
      default -> status;
    };
  }

  private static String friendlyCollectorError(String errCode, boolean en) {
    if (errCode == null) return en ? "temporarily unavailable" : "hệ thống tạm gián đoạn";
    return switch (errCode.toUpperCase(Locale.ROOT)) {
      case "COLLECTION_TIMEOUT", "UPSTREAM_TIMEOUT" ->
          en ? "request timed out after waiting" : "quá thời gian chờ phản hồi";
      case "POST_PRIVATE_OR_UNAVAILABLE" ->
          en ? "post is private or not publicly visible" : "bài đăng đang ở chế độ riêng tư hoặc chưa mở công khai";
      case "POST_NOT_FOUND" ->
          en ? "post link could not be found" : "không tìm thấy bài đăng từ đường dẫn đã nhập";
      case "RATE_LIMITED" ->
          en ? "social platform temporarily limited requests" : "nền tảng mạng xã hội tạm giới hạn lượt truy cập";
      case "NO_METRICS_AVAILABLE" ->
          en ? "no public numbers are visible on the post yet" : "bài đăng hiện chưa hiển thị số liệu công khai";
      default ->
          en ? "auto-collection is temporarily busy" : "hệ thống lấy số liệu tự động tạm bận";
    };
  }

  private List<CopilotActionDto> defaultActions(AuthorizedCopilotContext context, UUID campaignId) {
    boolean en = "en".equals(context.locale());
    UUID effectiveCampaignId = campaignId != null ? campaignId : context.campaignId();
    if (context.actor().isCreator()) {
      return List.of(
          new CopilotActionDto(
              "OPEN_CREATOR_PORTAL",
              en ? "Open Creator Workspace" : "Mở không gian làm việc",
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
            en ? "View Performance Report" : "Xem báo cáo hiệu quả",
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

  private static String findRawFactValue(List<CopilotFactDto> facts, String id) {
    for (CopilotFactDto f : facts) {
      if (id.equals(f.id())) return f.value();
    }
    return null;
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
      case "actualCost" -> en ? "Actual cost" : "Chi phí thực tế";
      case "gmv" -> en ? "Order value (GMV)" : "Giá trị đơn hàng (GMV)";
      case "revenue" -> en ? "Net revenue" : "Doanh thu thuần";
      case "roas" -> "ROAS";
      case "roi" -> "ROI";
      case "cpm" -> "CPM";
      case "cpe" -> "CPE";
      default -> key;
    };
  }
}
