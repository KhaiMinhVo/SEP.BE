package com.influencermatch.backend.campaign.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.influencermatch.backend.brand.enums.Platform;
import com.influencermatch.backend.campaign.dto.*;
import com.influencermatch.backend.campaign.enums.*;
import com.influencermatch.backend.campaign.repository.RecommendationRunRepository;
import com.influencermatch.backend.campaign.service.*;
import com.influencermatch.backend.exception.*;
import com.influencermatch.backend.recommendation.controller.AiRecommendationController;
import com.influencermatch.backend.recommendation.dto.*;
import com.influencermatch.backend.recommendation.engine.presentation.enums.DisplayMode;
import com.influencermatch.backend.recommendation.service.AiRecommendationService;
import com.influencermatch.backend.relationship.controller.ShortlistController;
import com.influencermatch.backend.relationship.dto.*;
import com.influencermatch.backend.relationship.enums.*;
import com.influencermatch.backend.relationship.service.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableHandlerMethodArgumentResolver;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@SpringJUnitWebConfig(CampaignRecommendationShortlistControllerIntegrationTest.Config.class)
class CampaignRecommendationShortlistControllerIntegrationTest {

  @Configuration
  @EnableWebMvc
  @EnableWebSecurity
  @EnableMethodSecurity
  static class Config implements WebMvcConfigurer {
    @Override
    public void addArgumentResolvers(
        List<org.springframework.web.method.support.HandlerMethodArgumentResolver> resolvers) {
      resolvers.add(new PageableHandlerMethodArgumentResolver());
    }

    @Bean
    CampaignController campaignController(
        CampaignService s, GeminiCampaignAutofillService a, CampaignDeletionService d) {
      return new CampaignController(s, a, d);
    }

    @Bean
    AiRecommendationController aiRecommendationController(
        AiRecommendationService a,
        RecommendationRunRepository r,
        CampaignOwnershipService o) {
      return new AiRecommendationController(a, r, o);
    }

    @Bean
    ShortlistController shortlistController(
        ShortlistService s, ShortlistCompareService c, ShortlistNotificationService n) {
      return new ShortlistController(s, c, n);
    }

    @Bean
    GlobalExceptionHandler globalExceptionHandler() {
      return new GlobalExceptionHandler();
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
      return http.csrf(csrf -> csrf.disable())
          .authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
          .build();
    }
  }

  @Autowired WebApplicationContext context;
  @MockBean CampaignService campaignService;
  @MockBean GeminiCampaignAutofillService autofillService;
  @MockBean CampaignDeletionService deletionService;
  @MockBean AiRecommendationService aiRecommendationService;
  @MockBean RecommendationRunRepository recommendationRunRepository;
  @MockBean CampaignOwnershipService ownershipService;
  @MockBean ShortlistService shortlistService;
  @MockBean ShortlistCompareService shortlistCompareService;
  @MockBean ShortlistNotificationService shortlistNotificationService;

  private MockMvc mvc;
  private final UUID campaignId = UUID.fromString("11111111-1111-4111-8111-111111111111");
  private final UUID brandId = UUID.fromString("22222222-2222-4222-8222-222222222222");
  private final UUID creatorId = UUID.fromString("33333333-3333-4333-8333-333333333333");

  @BeforeEach
  void setUp() {
    reset(campaignService, deletionService, aiRecommendationService, shortlistService);
    mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
  }

  private CampaignResponse campaignResponse(CampaignStatus status, long revision) {
    return new CampaignResponse(
        campaignId,
        brandId,
        "QA Campaign",
        "Sunscreen",
        CampaignObjective.AWARENESS,
        List.of("Gen Z"),
        "Video",
        LocalDate.of(2026, 12, 14),
        LocalDate.of(2026, 12, 28),
        status,
        List.of(Platform.TIKTOK),
        List.of("BEAUTY"),
        List.of("VN"),
        10_000L,
        100_000L,
        null,
        null,
        null,
        null,
        "Brief",
        CreatorMode.SINGLE,
        1,
        List.of(),
        BigDecimal.valueOf(10_000_000),
        "VND",
        null,
        null,
        null,
        revision,
        1,
        null,
        "READY",
        null,
        null,
        null,
        null);
  }

  private static String validCampaignJson() {
    return """
        {
          "name": "QA Updated Campaign",
          "productService": "Sunscreen",
          "objective": "AWARENESS",
          "platforms": ["TIKTOK"],
          "niches": ["BEAUTY"],
          "totalBudget": 10000000,
          "currency": "VND"
        }
        """;
  }

  @Test
  @DisplayName("TC-341: GET /campaigns/{id} returns 200 and authoritative ETag")
  void tc341_getCampaignReturnsETag() throws Exception {
    when(campaignService.get(eq(campaignId), any()))
        .thenReturn(campaignResponse(CampaignStatus.DRAFT, 2L));

    mvc.perform(
            get("/campaigns/{id}", campaignId)
                .with(user("brand@qa.test").authorities(() -> "VIEW_OWN_CAMPAIGN")))
        .andExpect(status().isOk())
        .andExpect(header().string("ETag", "\"campaign:" + campaignId + ":r2\""))
        .andExpect(jsonPath("$.success").value(true))
        .andExpect(jsonPath("$.data.campaignRevision").value(2));
  }

  @Test
  @DisplayName("TC-342: PUT /campaigns/{id} without If-Match returns PRECONDITION_REQUIRED (428)")
  void tc342_updateWithoutIfMatchReturns428() throws Exception {
    when(campaignService.update(eq(campaignId), any(), any(), isNull()))
        .thenThrow(new BusinessException(ErrorCode.PRECONDITION_REQUIRED, "If-Match is required"));

    mvc.perform(
            put("/campaigns/{id}", campaignId)
                .with(user("brand@qa.test").authorities(() -> "UPDATE_CAMPAIGN"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(validCampaignJson()))
        .andExpect(status().isPreconditionRequired())
        .andExpect(jsonPath("$.code").value("PRECONDITION_REQUIRED"));
  }

  @Test
  @DisplayName("TC-343: PUT /campaigns/{id} with malformed If-Match returns VALIDATION_ERROR (400)")
  void tc343_updateWithMalformedIfMatchReturns400() throws Exception {
    when(campaignService.update(eq(campaignId), any(), any(), eq("invalid-tag")))
        .thenThrow(new ValidationException("Malformed If-Match header"));

    mvc.perform(
            put("/campaigns/{id}", campaignId)
                .with(user("brand@qa.test").authorities(() -> "UPDATE_CAMPAIGN"))
                .header("If-Match", "invalid-tag")
                .contentType(MediaType.APPLICATION_JSON)
                .content(validCampaignJson()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
  }

  @Test
  @DisplayName("TC-344: PUT /campaigns/{id} with stale If-Match returns CAMPAIGN_REVISION_CONFLICT (409)")
  void tc344_updateWithStaleIfMatchReturns409() throws Exception {
    when(campaignService.update(eq(campaignId), any(), any(), eq("\"campaign:" + campaignId + ":r0\"")))
        .thenThrow(
            new BusinessException(ErrorCode.CAMPAIGN_REVISION_CONFLICT, "Campaign revision changed"));

    mvc.perform(
            put("/campaigns/{id}", campaignId)
                .with(user("brand@qa.test").authorities(() -> "UPDATE_CAMPAIGN"))
                .header("If-Match", "\"campaign:" + campaignId + ":r0\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content(validCampaignJson()))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CAMPAIGN_REVISION_CONFLICT"));
  }

  @Test
  @DisplayName("TC-345: PATCH /campaigns/{id}/archive returns 200 ARCHIVED and updated ETag")
  void tc345_archiveReturnsArchivedAndETag() throws Exception {
    String tag = "\"campaign:" + campaignId + ":r1\"";
    when(campaignService.archive(eq(campaignId), any(), eq(tag)))
        .thenReturn(campaignResponse(CampaignStatus.ARCHIVED, 2L));

    mvc.perform(
            patch("/campaigns/{id}/archive", campaignId)
                .with(user("brand@qa.test").authorities(() -> "CHANGE_CAMPAIGN_STATUS"))
                .header("If-Match", tag))
        .andExpect(status().isOk())
        .andExpect(header().string("ETag", "\"campaign:" + campaignId + ":r2\""))
        .andExpect(jsonPath("$.data.status").value("ARCHIVED"));
  }

  @Test
  @DisplayName("TC-346: DELETE /campaigns/{id} with If-Match returns 204 No Content")
  void tc346_deleteDraftReturns204() throws Exception {
    String tag = "\"campaign:" + campaignId + ":r0\"";

    mvc.perform(
            delete("/campaigns/{id}", campaignId)
                .with(user("brand@qa.test").authorities(() -> "CHANGE_CAMPAIGN_STATUS"))
                .header("If-Match", tag))
        .andExpect(status().isNoContent());

    verify(deletionService).deleteDraft(campaignId, tag);
  }

  @Test
  @DisplayName("TC-347 & TC-348: POST /ai/campaign-autofill validates prompt min 10 and max 1000")
  void tc347_348_autofillPromptBounds() throws Exception {
    mvc.perform(
            post("/ai/campaign-autofill")
                .with(user("brand@qa.test").authorities(() -> "CREATE_CAMPAIGN"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"prompt\":\"123456789\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

    String tooLong = "a".repeat(1001);
    mvc.perform(
            post("/ai/campaign-autofill")
                .with(user("brand@qa.test").authorities(() -> "CREATE_CAMPAIGN"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"prompt\":\"" + tooLong + "\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
  }

  @Test
  @DisplayName("TC-349..358: AI recommendation endpoint headers, validation, embedding pending, and runs")
  void tc349_to_358_aiRecommendationControllerContracts() throws Exception {
    RecommendationResponseDto okDto =
        RecommendationResponseDto.builder().campaignId(campaignId).totalCandidates(1).build();

    // TC-349: missing Idempotency-Key
    when(aiRecommendationService.recommendKocs(
            eq(campaignId), anyInt(), any(), any(), any(), isNull(), any()))
        .thenThrow(new ValidationException("Idempotency-Key is required (1-100 safe characters)"));
    mvc.perform(
            post("/campaigns/{id}/ai-recommendations", campaignId)
                .with(user("brand@qa.test").authorities(() -> "RUN_RECOMMENDATION")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

    // TC-350 & TC-353: 100-char Idempotency-Key accepted & replay returns 200
    String key100 = "k".repeat(100);
    when(aiRecommendationService.recommendKocs(
            eq(campaignId), eq(30), eq(CandidateSource.SHORTLIST), eq(DisplayMode.BEST_MATCH), any(), eq(key100), any()))
        .thenReturn(okDto);
    mvc.perform(
            post("/campaigns/{id}/ai-recommendations", campaignId)
                .with(user("brand@qa.test").authorities(() -> "RUN_RECOMMENDATION"))
                .header("Idempotency-Key", key100))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.success").value(true))
        .andExpect(jsonPath("$.data.totalCandidates").value(1));

    // TC-351 & TC-352: 101-char key & invalid chars rejected
    String key101 = "k".repeat(101);
    when(aiRecommendationService.recommendKocs(
            eq(campaignId), anyInt(), any(), any(), any(), eq(key101), any()))
        .thenThrow(new ValidationException("Idempotency-Key is required (1-100 safe characters)"));
    mvc.perform(
            post("/campaigns/{id}/ai-recommendations", campaignId)
                .with(user("brand@qa.test").authorities(() -> "RUN_RECOMMENDATION"))
                .header("Idempotency-Key", key101))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

    when(aiRecommendationService.recommendKocs(
            eq(campaignId), anyInt(), any(), any(), any(), eq("invalid key"), any()))
        .thenThrow(new ValidationException("Idempotency-Key is required (1-100 safe characters)"));
    mvc.perform(
            post("/campaigns/{id}/ai-recommendations", campaignId)
                .with(user("brand@qa.test").authorities(() -> "RUN_RECOMMENDATION"))
                .header("Idempotency-Key", "invalid key"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

    // TC-354: DISCOVERY source rejected
    when(aiRecommendationService.recommendKocs(
            eq(campaignId), anyInt(), eq(CandidateSource.DISCOVERY), any(), any(), eq("valid-key"), any()))
        .thenThrow(new BadRequestException("Use database discovery before recommendation"));
    mvc.perform(
            post("/campaigns/{id}/ai-recommendations", campaignId)
                .with(user("brand@qa.test").authorities(() -> "RUN_RECOMMENDATION"))
                .param("candidateSource", "DISCOVERY")
                .header("Idempotency-Key", "valid-key"))
        .andExpect(status().isBadRequest());

    // TC-355 & TC-356: duplicate creatorIds and >100 creatorIds rejected
    when(aiRecommendationService.recommendKocs(
            eq(campaignId), anyInt(), any(), any(), argThat(ids -> ids != null && ids.size() == 2), eq("dup-key"), any()))
        .thenThrow(new ValidationException("Duplicate creator IDs"));
    mvc.perform(
            post("/campaigns/{id}/ai-recommendations", campaignId)
                .with(user("brand@qa.test").authorities(() -> "RUN_RECOMMENDATION"))
                .param("creatorIds", creatorId.toString(), creatorId.toString())
                .header("Idempotency-Key", "dup-key"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

    when(aiRecommendationService.recommendKocs(
            eq(campaignId), anyInt(), any(), any(), argThat(ids -> ids != null && ids.size() == 101), eq("over-100"), any()))
        .thenThrow(new ValidationException("Maximum 100 creator IDs allowed"));
    String[] ids101 = new String[101];
    for (int i = 0; i < 101; i++) ids101[i] = UUID.randomUUID().toString();
    mvc.perform(
            post("/campaigns/{id}/ai-recommendations", campaignId)
                .with(user("brand@qa.test").authorities(() -> "RUN_RECOMMENDATION"))
                .param("creatorIds", ids101)
                .header("Idempotency-Key", "over-100"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

    // TC-357: unready embedding -> 409 CAMPAIGN_EMBEDDING_NOT_READY
    when(aiRecommendationService.recommendKocs(
            eq(campaignId), anyInt(), any(), any(), any(), eq("pending-emb"), any()))
        .thenThrow(new CampaignEmbeddingPendingException("PENDING"));
    mvc.perform(
            post("/campaigns/{id}/ai-recommendations", campaignId)
                .with(user("brand@qa.test").authorities(() -> "RUN_RECOMMENDATION"))
                .header("Idempotency-Key", "pending-emb"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CAMPAIGN_EMBEDDING_NOT_READY"));

    // TC-358: GET /runs -> 200
    when(aiRecommendationService.runs(campaignId)).thenReturn(List.of());
    mvc.perform(
            get("/campaigns/{id}/ai-recommendations/runs", campaignId)
                .with(user("brand@qa.test").authorities(() -> "VIEW_OWN_RECOMMENDATION")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.success").value(true));
  }

  @Test
  @DisplayName("TC-359 & TC-360: POST /ai-recommendations/feedback rejects missing creatorId and blank action")
  void tc359_360_feedbackValidation() throws Exception {
    mvc.perform(
            post("/campaigns/{id}/ai-recommendations/feedback", campaignId)
                .with(user("brand@qa.test").authorities(() -> "RUN_RECOMMENDATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"action\":\"REJECT\",\"reasonCode\":\"PRICE_TOO_HIGH\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
        .andExpect(jsonPath("$.fieldErrors.creatorId").exists());

    mvc.perform(
            post("/campaigns/{id}/ai-recommendations/feedback", campaignId)
                .with(user("brand@qa.test").authorities(() -> "RUN_RECOMMENDATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"creatorId\":\"" + creatorId + "\",\"action\":\"   \"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
        .andExpect(jsonPath("$.fieldErrors.action").exists());
  }

  @Test
  @DisplayName("TC-104..106 & TC-361..364: Shortlist controller validation, RBAC, batch bounds, and filters")
  void tc104_to_106_and_361_to_364_shortlistContracts() throws Exception {
    // TC-104: duplicate creator returns ALREADY_EXISTS
    ShortlistItemDto existing =
        ShortlistItemDto.builder()
            .creatorId(creatorId)
            .action("ALREADY_EXISTS")
            .status(ShortlistStatus.SAVED)
            .message("Already in shortlist")
            .build();
    when(shortlistService.addCreatorToShortlist(eq(campaignId), any())).thenReturn(existing);
    mvc.perform(
            post("/campaigns/{id}/shortlist", campaignId)
                .with(user("brand@qa.test").authorities(() -> "MANAGE_OWN_SHORTLIST"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"creatorId\":\"" + creatorId + "\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.action").value("ALREADY_EXISTS"));

    // TC-105: malformed campaignId or invalid enum -> 400
    mvc.perform(
            post("/campaigns/{id}/shortlist", "not-a-uuid")
                .with(user("brand@qa.test").authorities(() -> "MANAGE_OWN_SHORTLIST"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"creatorId\":\"" + creatorId + "\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

    mvc.perform(
            post("/campaigns/{id}/shortlist", campaignId)
                .with(user("brand@qa.test").authorities(() -> "MANAGE_OWN_SHORTLIST"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"creatorId\":\"" + creatorId + "\",\"priority\":\"INVALID_ENUM\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));

    // TC-106: Creator role without MANAGE_OWN_SHORTLIST -> 403 ACCESS_DENIED
    mvc.perform(
            get("/campaigns/{id}/shortlist", campaignId)
                .with(user("creator@qa.test").authorities(() -> "VIEW_CREATOR_PORTAL")))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));

    // TC-361: empty batch -> 400 VALIDATION_ERROR
    mvc.perform(
            post("/campaigns/{id}/shortlist/batch", campaignId)
                .with(user("brand@qa.test").authorities(() -> "MANAGE_OWN_SHORTLIST"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"creatorIds\":[]}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

    // TC-362: 101 creators batch -> 400 VALIDATION_ERROR
    StringBuilder sb = new StringBuilder("{\"creatorIds\":[");
    for (int i = 0; i < 101; i++) {
      if (i > 0) sb.append(',');
      sb.append('"').append(UUID.randomUUID()).append('"');
    }
    sb.append("]}");
    mvc.perform(
            post("/campaigns/{id}/shortlist/batch", campaignId)
                .with(user("brand@qa.test").authorities(() -> "MANAGE_OWN_SHORTLIST"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(sb.toString()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

    // TC-363: null entry in batch -> 400 VALIDATION_ERROR
    mvc.perform(
            post("/campaigns/{id}/shortlist/batch", campaignId)
                .with(user("brand@qa.test").authorities(() -> "MANAGE_OWN_SHORTLIST"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"creatorIds\":[null]}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

    // TC-364: filter by priority=HIGH&platform=TIKTOK -> 200
    when(shortlistService.getShortlistByCampaign(
            eq(campaignId), isNull(), eq(ShortlistPriority.HIGH), eq("TIKTOK"), any(Pageable.class)))
        .thenReturn(new PageImpl<>(List.of(existing), org.springframework.data.domain.PageRequest.of(0, 20), 1));
    mvc.perform(
            get("/campaigns/{id}/shortlist", campaignId)
                .with(user("brand@qa.test").authorities(() -> "MANAGE_OWN_SHORTLIST"))
                .param("priority", "HIGH")
                .param("platform", "TIKTOK"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.content[0].creatorId").value(creatorId.toString()));
  }
}
