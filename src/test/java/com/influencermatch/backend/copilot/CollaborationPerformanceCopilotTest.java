package com.influencermatch.backend.copilot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencermatch.backend.brand.enums.Platform;
import com.influencermatch.backend.campaign.dto.CampaignResponse;
import com.influencermatch.backend.campaign.enums.CampaignObjective;
import com.influencermatch.backend.campaign.enums.CampaignStatus;
import com.influencermatch.backend.campaign.enums.CreatorMode;
import com.influencermatch.backend.campaign.history.CampaignHistoryService;
import com.influencermatch.backend.campaign.history.HistoryDtos;
import com.influencermatch.backend.cooperation.CollaborationExecution;
import com.influencermatch.backend.cooperation.PostMetricCollections;
import com.influencermatch.backend.copilot.adapters.collaboration.CollaborationPerformanceCopilotAdapter;
import com.influencermatch.backend.copilot.core.CopilotMode;
import com.influencermatch.backend.copilot.core.CopilotPromptSanitizer;
import com.influencermatch.backend.copilot.core.CopilotRateLimiter;
import com.influencermatch.backend.copilot.core.CopilotResponseValidator;
import com.influencermatch.backend.copilot.core.CopilotService;
import com.influencermatch.backend.copilot.core.CopilotStatus;
import com.influencermatch.backend.copilot.dto.CopilotChatRequest;
import com.influencermatch.backend.copilot.dto.CopilotContextRequest;
import com.influencermatch.backend.copilot.dto.CopilotFactDto;
import com.influencermatch.backend.copilot.dto.CopilotSectionDto;
import com.influencermatch.backend.copilot.provider.AiProviderGateway;
import com.influencermatch.backend.copilot.provider.CopilotProviderResult;
import com.influencermatch.backend.copilot.registry.CopilotDomainRegistry;
import com.influencermatch.backend.exception.ForbiddenException;
import com.influencermatch.backend.exception.ValidationException;
import com.influencermatch.backend.security.permission.Permission;
import com.influencermatch.backend.user.enums.Role;
import com.influencermatch.backend.user.enums.UserStatus;
import com.influencermatch.backend.user.model.User;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

class CollaborationPerformanceCopilotTest {

  private static final Instant FIXED_NOW = Instant.parse("2026-12-19T15:00:00Z");
  private final Clock clock = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
  private final ObjectMapper json = new ObjectMapper();

  private CollaborationExecution collaborationExecution;
  private PostMetricCollections postMetricCollections;
  private CampaignHistoryService campaignHistoryService;
  private AiProviderGateway aiGateway;
  private CopilotService copilotService;

  @BeforeEach
  void setUp() {
    collaborationExecution = mock(CollaborationExecution.class);
    postMetricCollections = mock(PostMetricCollections.class);
    campaignHistoryService = mock(CampaignHistoryService.class);
    aiGateway = mock(AiProviderGateway.class);

    var adapter =
        new CollaborationPerformanceCopilotAdapter(
            collaborationExecution, postMetricCollections, campaignHistoryService, clock);
    var registry = new CopilotDomainRegistry(List.of(adapter));
    copilotService =
        new CopilotService(
            registry,
            aiGateway,
            new CopilotPromptSanitizer(),
            new CopilotResponseValidator(),
            new CopilotRateLimiter(clock),
            clock);
  }

  @AfterEach
  void tearDown() {
    SecurityContextHolder.clearContext();
  }

  private void authenticate(Role role, Permission... perms) {
    User u = new User();
    u.setId(UUID.randomUUID());
    u.setRole(role);
    u.setStatus(UserStatus.ACTIVE);
    u.setAuthVersion(1L);
    var authorities = Arrays.stream(perms).map(p -> new SimpleGrantedAuthority(p.name())).toList();
    SecurityContextHolder.getContext()
        .setAuthentication(new UsernamePasswordAuthenticationToken(u, null, authorities));
  }

  private String findFactValue(List<CopilotFactDto> facts, String id) {
    return facts.stream()
        .filter(f -> id.equals(f.id()))
        .findFirst()
        .orElseThrow(() -> new AssertionError("Missing fact id: " + id))
        .value();
  }

  @Test
  void brandContextExposesFriendlyProvenanceZeroVsMissingPrecomputedFinancialsAndStripsDevTokens()
      throws Exception {
    authenticate(Role.BRAND, Permission.MANAGE_OWN_COLLABORATION);
    UUID collabId = UUID.randomUUID();
    UUID campaignId = UUID.randomUUID();
    UUID unitId = UUID.randomUUID();
    UUID pubId = UUID.randomUUID();
    UUID collectionId = UUID.randomUUID();

    var snapshot =
        json.readTree(
            """
            {
              "id": "%s",
              "campaignId": "%s",
              "status": "IN_PROGRESS",
              "executionRevision": 7,
              "managementMode": "CREATOR_COLLABORATIVE",
              "paymentStatus": "PENDING",
              "deliverables": [
                {
                  "id": "%s",
                  "contentType": "TikTok Video",
                  "status": "APPROVED",
                  "submissionRevision": 2,
                  "publications": [
                    {
                      "id": "%s",
                      "submissionRevision": 2,
                      "url": "https://www.tiktok.com/@creator/video/7649262001746758932",
                      "earlyPublication": false,
                      "exceptionAcknowledged": false
                    }
                  ]
                }
              ],
              "exitRequests": [],
              "acceptances": [],
              "outcomeRevisions": [
                {
                  "revision": 3,
                  "source": "SELF_REPORTED",
                  "payload": {
                    "currency": "VND",
                    "financialConfirmed": true,
                    "gmv": 15000000,
                    "revenue": 12000000,
                    "posts": [
                      {
                        "deliverableId": "%s",
                        "submissionRevision": 2,
                        "views": 12000,
                        "likes": 0,
                        "comments": 35,
                        "unavailableMetrics": ["shares", "clicks"],
                        "collectionId": "%s",
                        "metricSources": {
                          "views": "PUBLIC_POST_CRAWL",
                          "likes": "PUBLIC_POST_CRAWL",
                          "comments": "SELF_REPORTED"
                        }
                      }
                    ]
                  },
                  "calculation": {
                    "metricSource": "MIXED",
                    "actualCost": 5000000,
                    "roas": 3.0,
                    "roi": 1.4
                  }
                }
              ]
            }
            """
                .formatted(collabId, campaignId, unitId, pubId, unitId, collectionId));

    var collectorHistory =
        json.readTree(
            """
            [
              {
                "id": "%s",
                "publicationId": "%s",
                "status": "SUCCEEDED",
                "collectedAt": "2026-12-19T14:30:00Z"
              }
            ]
            """
                .formatted(collectionId, pubId));

    when(collaborationExecution.read(collabId)).thenReturn(snapshot);
    when(postMetricCollections.history(collabId, unitId)).thenReturn(collectorHistory);
    // Simulate Gemini echoing raw tokens "(NULL_UNAVAILABLE)" and "MIXED" -> verifyAnswer must sanitize them!
    when(aiGateway.generate(any(), any()))
        .thenReturn(
            CopilotProviderResult.success(
                "Ấn phẩm TikTok Video đã ghi nhận 12.000 lượt xem, 0 lượt thích thực tế, còn lượt chia sẻ hiện chưa có dữ liệu (NULL_UNAVAILABLE) với nguồn MIXED.",
                List.of(
                    CopilotSectionDto.facts(
                        "Số liệu bài đăng",
                        List.of("execution_revision", "kpi_views", "kpi_likes", "kpi_shares", "outcome_metric_source"))),
                List.of(),
                List.of("Trạng thái nghiệm thu hiện tại ra sao?"),
                95L));

    var req =
        new CopilotChatRequest(
            "req-c3-brand",
            "COLLABORATION_PERFORMANCE",
            "WF-03",
            new CopilotContextRequest(campaignId, "DELIVERABLE", collabId + ":" + unitId, null),
            "Chỉ số bài đăng có nguồn từ đâu và trường nào thiếu?",
            "vi",
            List.of());

    var res = copilotService.chat(req);

    assertThat(res.status()).isEqualTo(CopilotStatus.SUCCESS);
    assertThat(res.mode()).isEqualTo(CopilotMode.AI);
    assertThat(res.answer())
        .doesNotContain("NULL_UNAVAILABLE", "MIXED", "PUBLIC_POST_CRAWL", "SELF_REPORTED")
        .contains("kết hợp lấy tự động và nhập bổ sung");
    assertThat(findFactValue(res.facts(), "collaboration_status")).isEqualTo("Đang thực hiện");
    assertThat(findFactValue(res.facts(), "kpi_views")).isEqualTo("12000");
    assertThat(findFactValue(res.facts(), "kpi_likes")).isEqualTo("0"); // Real 0 preserved as "0"
    assertThat(findFactValue(res.facts(), "kpi_shares")).isNull(); // Missing preserved as null, NEVER "0"
    assertThat(findFactValue(res.facts(), "kpi_clicks")).isNull();
    assertThat(findFactValue(res.facts(), "kpi_unavailable_metrics")).isEqualTo("Chia sẻ, Lượt nhấp");
    assertThat(findFactValue(res.facts(), "outcome_metric_source"))
        .isEqualTo("Kết hợp lấy tự động & nhập bổ sung");
    assertThat(findFactValue(res.facts(), "measurement_collection_id")).isEqualTo(collectionId.toString());
    assertThat(findFactValue(res.facts(), "actual_cost")).isEqualTo("5000000");
    assertThat(findFactValue(res.facts(), "precomputed_roas")).isEqualTo("3");
    // Internal execution_revision is filtered out of displayed FACTS section
    assertThat(res.sections().get(0).factIds()).doesNotContain("execution_revision");
    assertThat(res.actions()).extracting("path").contains("/collaboration?campaignId=" + campaignId);
  }

  @Test
  void creatorContextEnforcesPrivacyFriendlyCollectorFallbackAndNonAdjudicationForDisputes()
      throws Exception {
    authenticate(Role.CREATOR, Permission.RESPOND_OWN_COOPERATION);
    UUID collabId = UUID.randomUUID();
    UUID campaignId = UUID.randomUUID();
    UUID unitId = UUID.randomUUID();
    UUID pubId = UUID.randomUUID();

    var creatorSnapshot =
        json.readTree(
            """
            {
              "id": "%s",
              "campaignId": "%s",
              "status": "AWAITING_REVIEW",
              "executionRevision": 9,
              "managementMode": "CREATOR_COLLABORATIVE",
              "paymentStatus": "DISPUTED",
              "deliverables": [
                {
                  "id": "%s",
                  "contentType": "Instagram Reel",
                  "status": "APPROVED",
                  "submissionRevision": 1,
                  "publications": [
                    {
                      "id": "%s",
                      "submissionRevision": 1,
                      "url": "https://www.instagram.com/reel/ABC123/"
                    }
                  ]
                }
              ],
              "exitRequests": [{"id": "ex-1", "resolvedAt": null}],
              "acceptances": [{"id": "acc-1", "outcomeRevision": 1, "reopenedAt": null}],
              "outcomeRevisions": [
                {
                  "revision": 1,
                  "source": "SELF_REPORTED",
                  "payload": {
                    "posts": [
                      {
                        "deliverableId": "%s",
                        "submissionRevision": 1,
                        "views": 5000,
                        "likes": 200,
                        "comments": 10,
                        "shares": 0,
                        "unavailableMetrics": ["clicks"]
                      }
                    ]
                  },
                  "calculation": {
                    "metricSource": "SELF_REPORTED"
                  }
                }
              ]
            }
            """
                .formatted(collabId, campaignId, unitId, pubId, unitId));

    var failedCollectorHistory =
        json.readTree(
            """
            [
              {
                "id": "obs-failed",
                "publicationId": "%s",
                "status": "FAILED",
                "errorCode": "COLLECTION_TIMEOUT"
              }
            ]
            """
                .formatted(pubId));

    when(collaborationExecution.read(collabId)).thenReturn(creatorSnapshot);
    when(postMetricCollections.history(collabId, unitId)).thenReturn(failedCollectorHistory);
    when(aiGateway.generate(any(), any())).thenReturn(CopilotProviderResult.unavailable(500L, "TIMEOUT"));

    var req =
        new CopilotChatRequest(
            "req-c3-creator",
            "COLLABORATION_PERFORMANCE",
            "WF-03",
            new CopilotContextRequest(campaignId, "COLLABORATION", collabId.toString(), null),
            "Khiếu nại thanh toán và lỗi thu thập chỉ số xử lý thế nào?",
            "vi",
            List.of());

    var res = copilotService.chat(req);

    assertThat(res.status()).isEqualTo(CopilotStatus.SUCCESS);
    assertThat(res.mode()).isEqualTo(CopilotMode.DETERMINISTIC);
    assertThat(findFactValue(res.facts(), "acceptance_status")).isEqualTo("Đã nghiệm thu");
    assertThat(findFactValue(res.facts(), "collector_latest_status")).isEqualTo("quá thời gian chờ phản hồi");
    assertThat(findFactValue(res.facts(), "kpi_shares")).isEqualTo("0");
    assertThat(findFactValue(res.facts(), "kpi_clicks")).isNull();

    // Creator MUST NEVER receive Brand-private financial/ROI facts
    assertThat(res.facts())
        .extracting(CopilotFactDto::id)
        .doesNotContain("actual_cost", "reported_gmv", "reported_revenue", "precomputed_roas", "precomputed_roi");

    // Verify user-friendly Vietnamese with zero developer codes
    assertThat(res.answer())
        .doesNotContain("NULL_UNAVAILABLE", "SELF_REPORTED", "COLLECTION_TIMEOUT", "DISPUTED", "AWAITING_REVIEW")
        .contains("nhập số liệu thủ công")
        .contains("không phân xử");
    assertThat(res.limitations())
        .allSatisfy(item -> assertThat(item).doesNotContain("NULL_UNAVAILABLE", "COLLECTION_TIMEOUT", "SELF_REPORTED"))
        .anyMatch(item -> item.contains("nhập số liệu thủ công"))
        .anyMatch(item -> item.contains("không phân xử"));
    assertThat(res.actions()).extracting("path").containsExactly("/creator");
  }

  @Test
  void rbacBlocksUnauthorizedRolesAndProtectsCampaignReportFromCreatorAccess() {
    UUID campaignId = UUID.randomUUID();
    UUID collabId = UUID.randomUUID();

    authenticate(Role.DATA_MANAGER);
    var dmReq =
        new CopilotChatRequest(
            "req-dm",
            "COLLABORATION_PERFORMANCE",
            "WF-03",
            new CopilotContextRequest(campaignId, "COLLABORATION", collabId.toString(), null),
            "Tiến độ hợp tác?",
            "vi",
            List.of());
    assertThatThrownBy(() -> copilotService.chat(dmReq)).isInstanceOf(ForbiddenException.class);

    authenticate(Role.CREATOR, Permission.RESPOND_OWN_COOPERATION);
    var creatorCampaignReportReq =
        new CopilotChatRequest(
            "req-creator-report",
            "COLLABORATION_PERFORMANCE",
            "WF-03",
            new CopilotContextRequest(campaignId, "CAMPAIGN_REPORT", campaignId.toString(), null),
            "ROAS toàn chiến dịch là bao nhiêu?",
            "vi",
            List.of());
    assertThatThrownBy(() -> copilotService.chat(creatorCampaignReportReq))
        .isInstanceOf(ForbiddenException.class);

    authenticate(Role.BRAND, Permission.MANAGE_OWN_COLLABORATION);
    var emptyContextReq =
        new CopilotChatRequest(
            "req-empty",
            "COLLABORATION_PERFORMANCE",
            "WF-03",
            new CopilotContextRequest(null, null, null, null),
            "Tiến độ?",
            "vi",
            List.of());
    assertThatThrownBy(() -> copilotService.chat(emptyContextReq))
        .isInstanceOf(ValidationException.class);

    verify(aiGateway, never()).generate(any(), any());
  }

  @Test
  void brandCampaignReportPreservesUnavailableMetricsAsNullWithoutRecalculatingRoi() {
    authenticate(Role.BRAND, Permission.VIEW_OWN_CAMPAIGN);
    UUID campaignId = UUID.randomUUID();

    var sampleCampaign =
        new CampaignResponse(
            campaignId,
            UUID.randomUUID(),
            "Tết Campaign 2027",
            "Gift Box",
            CampaignObjective.AWARENESS,
            List.of("Gen Z"),
            "Short video",
            LocalDate.of(2026, 12, 1),
            LocalDate.of(2026, 12, 31),
            CampaignStatus.COMPLETED,
            List.of(Platform.TIKTOK),
            List.of("lifestyle"),
            List.of("Vietnam"),
            10_000L,
            200_000L,
            null,
            null,
            LocalDateTime.now(),
            LocalDateTime.now(),
            "Brief",
            CreatorMode.SINGLE,
            1,
            List.of(),
            new BigDecimal("20000000"),
            "VND",
            null,
            null,
            "AVAILABLE",
            1L,
            1,
            UUID.randomUUID(),
            "READY",
            "bkai-foundation-models/vietnamese-bi-encoder",
            "m3-embed-v1",
            Instant.now(),
            null);

    Map<String, HistoryDtos.Metric> metrics = new LinkedHashMap<>();
    var cov = new HistoryDtos.Coverage(1, 1, 1);
    metrics.put("views", new HistoryDtos.Metric(new BigDecimal("45000"), "AVAILABLE", List.of(), "COUNT", cov));
    metrics.put("likes", new HistoryDtos.Metric(BigDecimal.ZERO, "AVAILABLE", List.of(), "COUNT", cov));
    metrics.put("roas", new HistoryDtos.Metric(null, "UNAVAILABLE", List.of("MISSING_FINANCIAL_INPUT"), "RATIO", cov));

    var report =
        new HistoryDtos.Report(
            "v1", "v1", "ACCEPTED_REVIEWED", "MIXED", 1, 0, 0, 0, 1, List.of(), metrics);
    var detail =
        new HistoryDtos.Detail(
            sampleCampaign,
            "CURRENT_CAMPAIGN_RECORD",
            null,
            "MISSING",
            Map.of("CONFIRMED", 1L),
            report,
            List.of(),
            null);

    when(campaignHistoryService.detail(eq(campaignId), any())).thenReturn(detail);
    when(aiGateway.generate(any(), any())).thenReturn(CopilotProviderResult.unavailable(200L, "OFFLINE"));

    var req =
        new CopilotChatRequest(
            "req-report",
            "COLLABORATION_PERFORMANCE",
            "WF-03",
            new CopilotContextRequest(campaignId, "CAMPAIGN_REPORT", campaignId.toString(), null),
            "Tổng hợp hiệu quả chiến dịch?",
            "vi",
            List.of());

    var res = copilotService.chat(req);

    assertThat(res.status()).isEqualTo(CopilotStatus.SUCCESS);
    assertThat(res.mode()).isEqualTo(CopilotMode.DETERMINISTIC);
    assertThat(res.answer()).doesNotContain("NULL_UNAVAILABLE", "MIXED");
    assertThat(findFactValue(res.facts(), "report_views")).isEqualTo("45000");
    assertThat(findFactValue(res.facts(), "report_likes")).isEqualTo("0");
    assertThat(findFactValue(res.facts(), "report_roas")).isNull();
  }
}
