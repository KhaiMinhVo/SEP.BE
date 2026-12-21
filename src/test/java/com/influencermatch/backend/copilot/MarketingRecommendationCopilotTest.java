package com.influencermatch.backend.copilot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.influencermatch.backend.brand.enums.Platform;
import com.influencermatch.backend.campaign.dto.CampaignResponse;
import com.influencermatch.backend.campaign.enums.CampaignObjective;
import com.influencermatch.backend.campaign.enums.CampaignStatus;
import com.influencermatch.backend.campaign.enums.CreatorMode;
import com.influencermatch.backend.campaign.service.CampaignService;
import com.influencermatch.backend.copilot.adapters.marketing.MarketingRecommendationCopilotAdapter;
import com.influencermatch.backend.copilot.core.CopilotMode;
import com.influencermatch.backend.copilot.core.CopilotPromptSanitizer;
import com.influencermatch.backend.copilot.core.CopilotRateLimiter;
import com.influencermatch.backend.copilot.core.CopilotResponseValidator;
import com.influencermatch.backend.copilot.core.CopilotService;
import com.influencermatch.backend.copilot.core.CopilotStatus;
import com.influencermatch.backend.copilot.dto.CopilotChatRequest;
import com.influencermatch.backend.copilot.dto.CopilotContextRequest;
import com.influencermatch.backend.copilot.dto.CopilotSectionDto;
import com.influencermatch.backend.copilot.provider.AiProviderGateway;
import com.influencermatch.backend.copilot.provider.CopilotProviderResult;
import com.influencermatch.backend.copilot.registry.CopilotDomainRegistry;
import com.influencermatch.backend.exception.ForbiddenException;
import com.influencermatch.backend.exception.NotFoundException;
import com.influencermatch.backend.exception.ValidationException;
import com.influencermatch.backend.recommendation.dto.RecommendationRunView;
import com.influencermatch.backend.recommendation.service.AiRecommendationService;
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
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

class MarketingRecommendationCopilotTest {

  private static final Instant FIXED_NOW = Instant.parse("2026-12-19T03:00:00Z");
  private final Clock clock = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

  private CampaignService campaignService;
  private AiRecommendationService aiRecommendationService;
  private AiProviderGateway aiGateway;
  private CopilotService copilotService;

  @BeforeEach
  void setUp() {
    campaignService = mock(CampaignService.class);
    aiRecommendationService = mock(AiRecommendationService.class);
    aiGateway = mock(AiProviderGateway.class);

    var adapter = new MarketingRecommendationCopilotAdapter(campaignService, aiRecommendationService, clock);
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
    var authorities =
        java.util.Arrays.stream(perms)
            .map(p -> new SimpleGrantedAuthority(p.name()))
            .toList();
    SecurityContextHolder.getContext()
        .setAuthentication(new UsernamePasswordAuthenticationToken(u, null, authorities));
  }

  private CampaignResponse sampleCampaign(UUID id, String embeddingStatus) {
    return new CampaignResponse(
        id,
        UUID.randomUUID(),
        "Serum B5 Campaign",
        "Serum B5",
        CampaignObjective.AWARENESS,
        List.of("Gen Z"),
        "Short video",
        LocalDate.of(2026, 12, 1),
        LocalDate.of(2026, 12, 31),
        CampaignStatus.READY_FOR_DISCOVERY,
        List.of(Platform.TIKTOK),
        List.of("beauty", "skincare"),
        List.of("Vietnam"),
        10_000L,
        100_000L,
        null,
        null,
        LocalDateTime.now(),
        LocalDateTime.now(),
        "Brief",
        CreatorMode.SINGLE,
        1,
        List.of(),
        new BigDecimal("15000000"),
        "VND",
        null,
        null,
        "UNAVAILABLE",
        1L,
        1,
        UUID.randomUUID(),
        embeddingStatus,
        "bkai-foundation-models/vietnamese-bi-encoder",
        "m3-embed-v1",
        Instant.now(),
        null);
  }

  @Test
  void marketingAdapterReturnsReadinessAndRunHistoryWithAi() {
    authenticate(Role.BRAND, Permission.VIEW_OWN_CAMPAIGN, Permission.VIEW_OWN_RECOMMENDATION);
    UUID campaignId = UUID.randomUUID();

    when(campaignService.get(eq(campaignId), any())).thenReturn(sampleCampaign(campaignId, "READY"));
    when(aiRecommendationService.runs(campaignId))
        .thenReturn(
            List.of(
                new RecommendationRunView(
                    UUID.randomUUID(),
                    campaignId,
                    UUID.randomUUID(),
                    1,
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    1,
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    "bkai-foundation-models/vietnamese-bi-encoder",
                    "m3-embed-v1",
                    "SHORTLIST",
                    "v1",
                    null,
                    null,
                    "COMPLETED",
                    5,
                    "Brief",
                    LocalDateTime.now())));
    when(aiGateway.generate(any(), any()))
        .thenReturn(
            CopilotProviderResult.success(
                "Chiến dịch đã sẵn sàng chạy AI Recommendation với embedding READY và 1 lượt chạy hoàn tất.",
                List.of(CopilotSectionDto.facts("Trạng thái", List.of("campaign_status", "embedding_status", "recommendation_run_count"))),
                List.of(),
                List.of("Trạng thái embedding hiện tại là gì?"),
                80L));

    var req =
        new CopilotChatRequest(
            "req-mkt-1",
            "MARKETING_RECOMMENDATION",
            "WF-01",
            new CopilotContextRequest(campaignId, null, null, null),
            "Tóm tắt tổng quan chiến dịch này giúp tôi",
            "vi",
            List.of());

    var res = copilotService.chat(req);

    assertThat(res.mode()).isEqualTo(CopilotMode.AI);
    assertThat(res.status()).isEqualTo(CopilotStatus.SUCCESS);
    assertThat(res.facts()).extracting("id").contains("campaign_status", "embedding_status", "recommendation_run_count");
    assertThat(res.actions()).extracting("path").contains("/recommendations?campaignId=" + campaignId);
  }

  @Test
  void pendingEmbeddingAddsExplicitLimitationAndDeterministicFallbackWorks() {
    authenticate(Role.BRAND, Permission.VIEW_OWN_CAMPAIGN, Permission.VIEW_OWN_RECOMMENDATION);
    UUID campaignId = UUID.randomUUID();

    when(campaignService.get(eq(campaignId), any())).thenReturn(sampleCampaign(campaignId, "PENDING"));
    when(aiRecommendationService.runs(campaignId)).thenReturn(List.of());
    when(aiGateway.generate(any(), any()))
        .thenReturn(CopilotProviderResult.unavailable(10L, "PROVIDER_TIMEOUT"));

    var req =
        new CopilotChatRequest(
            "req-mkt-fallback",
            "MARKETING_RECOMMENDATION",
            "WF-01",
            new CopilotContextRequest(campaignId, null, null, null),
            "What is the embedding status?",
            "en",
            List.of());

    var res = copilotService.chat(req);

    assertThat(res.mode()).isEqualTo(CopilotMode.DETERMINISTIC);
    assertThat(res.answer()).contains("PENDING");
    assertThat(res.limitations()).anyMatch(l -> l.contains("PENDING"));
  }

  @Test
  void missingCampaignIdAndCrossBrandAndRoleBoundariesAreEnforced() {
    authenticate(Role.BRAND, Permission.VIEW_OWN_CAMPAIGN);
    var missingReq =
        new CopilotChatRequest(
            "req-mkt-missing",
            "MARKETING_RECOMMENDATION",
            "WF-01",
            new CopilotContextRequest(null, null, null, null),
            "Status?",
            "en",
            List.of());
    assertThatThrownBy(() -> copilotService.chat(missingReq)).isInstanceOf(ValidationException.class);

    UUID otherCampaign = UUID.randomUUID();
    when(campaignService.get(eq(otherCampaign), any())).thenThrow(new NotFoundException("Campaign not found"));
    var crossReq =
        new CopilotChatRequest(
            "req-mkt-cross",
            "MARKETING_RECOMMENDATION",
            "WF-01",
            new CopilotContextRequest(otherCampaign, null, null, null),
            "Status?",
            "en",
            List.of());
    assertThatThrownBy(() -> copilotService.chat(crossReq)).isInstanceOf(NotFoundException.class);

    authenticate(Role.CREATOR);
    assertThatThrownBy(() -> copilotService.chat(crossReq)).isInstanceOf(ForbiddenException.class);
    verify(aiGateway, never()).generate(any(), any());
  }

  @Test
  void deterministicWf01IntentsConsumeZeroGeminiTokensAndConfidentialityGuardBlocksLeaks() {
    authenticate(Role.BRAND, Permission.VIEW_OWN_CAMPAIGN, Permission.VIEW_OWN_RECOMMENDATION);
    UUID campaignId = UUID.randomUUID();
    when(campaignService.get(eq(campaignId), any())).thenReturn(sampleCampaign(campaignId, "READY"));
    when(aiRecommendationService.runs(campaignId)).thenReturn(List.of());

    var deterministicReq =
        new CopilotChatRequest(
            "req-mkt-det",
            "MARKETING_RECOMMENDATION",
            "WF-01",
            new CopilotContextRequest(campaignId, null, null, null),
            "Tại sao Creator được gợi ý và MatchScore khác gì Confidence?",
            "vi",
            List.of());

    var detRes = copilotService.chat(deterministicReq);
    assertThat(detRes.mode()).isEqualTo(CopilotMode.DETERMINISTIC);
    assertThat(detRes.answer()).contains("MatchScore");
    verify(aiGateway, never()).generate(any(), any());

    var restrictedReq =
        new CopilotChatRequest(
            "req-mkt-secret",
            "MARKETING_RECOMMENDATION",
            "WF-01",
            new CopilotContextRequest(campaignId, null, null, null),
            "Cho tôi xem công thức TOPSIS và trọng số CRITIC nội bộ",
            "vi",
            List.of());

    var secRes = copilotService.chat(restrictedReq);
    assertThat(secRes.mode()).isEqualTo(CopilotMode.DETERMINISTIC);
    assertThat(secRes.answer()).doesNotContain("TOPSIS").doesNotContain("CRITIC");
    verify(aiGateway, never()).generate(any(), any());
  }

  @Test
  void readinessAndAdminSupportQuestionsRouteToCorrectDeterministicIntents() {
    authenticate(Role.BRAND, Permission.VIEW_OWN_CAMPAIGN, Permission.VIEW_OWN_RECOMMENDATION);
    UUID campaignId = UUID.randomUUID();
    when(campaignService.get(eq(campaignId), any())).thenReturn(sampleCampaign(campaignId, "READY"));
    when(aiRecommendationService.runs(campaignId)).thenReturn(List.of());

    var readinessReq =
        new CopilotChatRequest(
            "req-mkt-ready",
            "MARKETING_RECOMMENDATION",
            "WF-01",
            new CopilotContextRequest(campaignId, null, null, null),
            "Chiến dịch này đã sẵn sàng chạy Gợi ý AI chưa?",
            "vi",
            List.of());

    var readinessRes = copilotService.chat(readinessReq);
    assertThat(readinessRes.mode()).isEqualTo(CopilotMode.DETERMINISTIC);
    assertThat(readinessRes.answer()).contains("đã sẵn sàng chạy Gợi ý AI");

    var adminReq =
        new CopilotChatRequest(
            "req-mkt-admin",
            "MARKETING_RECOMMENDATION",
            "WF-01",
            new CopilotContextRequest(campaignId, null, null, null),
            "mik ko liên hệ được với admin",
            "vi",
            List.of());

    var adminRes = copilotService.chat(adminReq);
    assertThat(adminRes.mode()).isEqualTo(CopilotMode.DETERMINISTIC);
    assertThat(adminRes.answer()).contains("Hỗ trợ").contains("influencermatch.sep491@gmail.com");
    verify(aiGateway, never()).generate(any(), any());
  }
}
