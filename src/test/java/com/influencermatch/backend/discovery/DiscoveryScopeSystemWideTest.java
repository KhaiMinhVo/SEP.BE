package com.influencermatch.backend.discovery;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencermatch.backend.brand.model.BrandProfile;
import com.influencermatch.backend.campaign.enums.CampaignStatus;
import com.influencermatch.backend.campaign.model.Campaign;
import com.influencermatch.backend.campaign.model.CampaignContext;
import com.influencermatch.backend.campaign.repository.CampaignContextRepository;
import com.influencermatch.backend.campaign.repository.CampaignRepository;
import com.influencermatch.backend.creator.client.AiServiceClient;
import com.influencermatch.backend.creator.repository.PublicCreatorMetricRepository;
import com.influencermatch.backend.discovery.dto.DiscoveryScope;
import com.influencermatch.backend.discovery.dto.DiscoverySearchRequest;
import com.influencermatch.backend.discovery.dto.HybridDiscoveryCreatorProjection;
import com.influencermatch.backend.discovery.service.CreatorDiscoveryService;
import com.influencermatch.backend.exception.ForbiddenException;
import com.influencermatch.backend.support.TestActors;
import com.influencermatch.backend.user.enums.Role;
import com.influencermatch.backend.user.model.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.SliceImpl;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DiscoveryScopeSystemWideTest {

    private static final UUID CAMPAIGN_ID = UUID.randomUUID();

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    private Campaign sampleCampaign(User ownerUser) {
        BrandProfile bp = new BrandProfile();
        bp.setUser(ownerUser);
        Campaign c = new Campaign();
        c.setId(CAMPAIGN_ID);
        c.setBrandProfile(bp);
        c.setStatus(CampaignStatus.READY_FOR_DISCOVERY);
        c.setPlatforms(List.of("TIKTOK"));
        c.setFollowerMin(10_000L);
        c.setFollowerMax(100_000L);
        c.setNiches(List.of("Beauty"));
        return c;
    }

    private HybridDiscoveryCreatorProjection mockRow(UUID creatorId, String platform, Long followers) {
        HybridDiscoveryCreatorProjection p = mock(HybridDiscoveryCreatorProjection.class);
        when(p.getId()).thenReturn(UUID.randomUUID());
        when(p.getCreatorId()).thenReturn(creatorId);
        when(p.getPlatform()).thenReturn(platform);
        when(p.getFollowers()).thenReturn(followers);
        when(p.getUserName()).thenReturn("creator_" + creatorId.toString().substring(0, 5));
        when(p.getDisplayName()).thenReturn("Creator");
        when(p.getCollectedAt()).thenReturn(LocalDateTime.now());
        return p;
    }

    @Test
    void systemWideAnnotatesEligibilityReasonsAndRelaxesCampaignConstraints() throws Exception {
        User brandUser = TestActors.user(Role.BRAND);
        TestActors.authenticate(brandUser);

        CampaignRepository campaignRepo = mock(CampaignRepository.class);
        CampaignContextRepository contextRepo = mock(CampaignContextRepository.class);
        PublicCreatorMetricRepository metricRepo = mock(PublicCreatorMetricRepository.class);
        AiServiceClient aiClient = mock(AiServiceClient.class);

        when(campaignRepo.findById(CAMPAIGN_ID)).thenReturn(Optional.of(sampleCampaign(brandUser)));

        UUID excludedId = UUID.randomUUID();
        CampaignContext ctx = new CampaignContext();
        ctx.setContextVersion(1);
        ctx.setContextData(new ObjectMapper().readTree("{\"excludedCreatorIds\":[\"" + excludedId + "\"]}"));
        when(contextRepo.findByCampaignIdOrderByContextVersionDesc(CAMPAIGN_ID)).thenReturn(List.of(ctx));

        var eligibleRow = mockRow(UUID.randomUUID(), "TIKTOK", 50_000L);
        var platformMismatchRow = mockRow(UUID.randomUUID(), "INSTAGRAM", 50_000L);
        var followerOutsideRow = mockRow(UUID.randomUUID(), "TIKTOK", 500_000L);
        var excludedRow = mockRow(excludedId, "TIKTOK", 50_000L);
        var missingFollowersRow = mockRow(UUID.randomUUID(), "TIKTOK", null);

        when(metricRepo.searchDiscoveryCreators(
            eq(false), anyList(), eq(false), anyList(), any(), isNull(),
            anyString(), eq(""), isNull(), any(), eq(false), anyList(), anyList(), anyList(), any(Pageable.class)
        )).thenReturn(new SliceImpl<>(List.of(
            eligibleRow, platformMismatchRow, followerOutsideRow, excludedRow, missingFollowersRow
        )));
        when(metricRepo.countDiscoveryCreators(
            eq(false), anyList(), eq(false), anyList(), any(), isNull(),
            anyString(), eq(""), isNull(), any(), eq(false), anyList(), anyList(), anyList()
        )).thenReturn(42L);

        CreatorDiscoveryService service = new CreatorDiscoveryService(campaignRepo, contextRepo, metricRepo, aiClient);
        DiscoverySearchRequest req = DiscoverySearchRequest.builder()
            .scope(DiscoveryScope.SYSTEM_WIDE)
            .page(0)
            .size(12)
            .build();

        Page<HybridDiscoveryCreatorProjection> page = service.discoverCreators(CAMPAIGN_ID, req);

        assertThat(page.getTotalElements()).isEqualTo(42L);
        assertThat(page.getContent()).hasSize(5);
        assertThat(page.getContent().get(0).getCampaignEligibility()).isEqualTo("MEETS_REQUIREMENTS");
        assertThat(page.getContent().get(1).getCampaignEligibility()).isEqualTo("OUTSIDE_REQUIREMENTS");
        assertThat(page.getContent().get(1).getEligibilityReasons()).containsExactly("PLATFORM_MISMATCH");
        assertThat(page.getContent().get(2).getCampaignEligibility()).isEqualTo("OUTSIDE_REQUIREMENTS");
        assertThat(page.getContent().get(2).getEligibilityReasons()).containsExactly("OUTSIDE_FOLLOWER_RANGE");
        assertThat(page.getContent().get(3).getCampaignEligibility()).isEqualTo("OUTSIDE_REQUIREMENTS");
        assertThat(page.getContent().get(3).getEligibilityReasons()).containsExactly("EXCLUDED_BY_FEEDBACK");
        assertThat(page.getContent().get(4).getCampaignEligibility()).isEqualTo("INSUFFICIENT_DATA");
        assertThat(page.getContent().get(4).getEligibilityReasons()).containsExactly("MISSING_FOLLOWERS");
    }

    @Test
    void systemWideRejectsOtherBrandsCampaign() {
        User ownerUser = TestActors.user(Role.BRAND);
        User otherUser = TestActors.user(Role.BRAND);
        TestActors.authenticate(otherUser);

        CampaignRepository campaignRepo = mock(CampaignRepository.class);
        CampaignContextRepository contextRepo = mock(CampaignContextRepository.class);
        PublicCreatorMetricRepository metricRepo = mock(PublicCreatorMetricRepository.class);
        AiServiceClient aiClient = mock(AiServiceClient.class);

        when(campaignRepo.findById(CAMPAIGN_ID)).thenReturn(Optional.of(sampleCampaign(ownerUser)));

        CreatorDiscoveryService service = new CreatorDiscoveryService(campaignRepo, contextRepo, metricRepo, aiClient);
        DiscoverySearchRequest req = DiscoverySearchRequest.builder()
            .scope(DiscoveryScope.SYSTEM_WIDE)
            .build();

        assertThatThrownBy(() -> service.discoverCreators(CAMPAIGN_ID, req))
            .isInstanceOf(ForbiddenException.class);
    }

    @Test
    void relaxationSuggestionsComputePositiveDeltasFromBaseline() {
        User brandUser = TestActors.user(Role.BRAND);
        TestActors.authenticate(brandUser);

        CampaignRepository campaignRepo = mock(CampaignRepository.class);
        CampaignContextRepository contextRepo = mock(CampaignContextRepository.class);
        PublicCreatorMetricRepository metricRepo = mock(PublicCreatorMetricRepository.class);
        AiServiceClient aiClient = mock(AiServiceClient.class);

        when(campaignRepo.findById(CAMPAIGN_ID)).thenReturn(Optional.of(sampleCampaign(brandUser)));
        // Baseline: hasPlatforms=true, hasNiches=true, followerMin=10000, followerMax=100000 -> 8
        when(metricRepo.countDiscoveryCreators(
            eq(true), anyList(), eq(true), anyList(), eq(10_000L), eq(100_000L),
            eq(""), eq(""), isNull(), any(), eq(false), anyList(), anyList(), anyList()
        )).thenReturn(8L);
        // Widened followers: hasPlatforms=true, hasNiches=true, followerMin=8000, followerMax=250000 -> 24 (+16)
        when(metricRepo.countDiscoveryCreators(
            eq(true), anyList(), eq(true), anyList(), eq(8_000L), eq(250_000L),
            eq(""), eq(""), isNull(), any(), eq(false), anyList(), anyList(), anyList()
        )).thenReturn(24L);
        // Relaxed niche: hasPlatforms=true, hasNiches=false, followerMin=10000, followerMax=100000 -> 19 (+11)
        when(metricRepo.countDiscoveryCreators(
            eq(true), anyList(), eq(false), anyList(), eq(10_000L), eq(100_000L),
            eq(""), eq(""), isNull(), any(), eq(false), anyList(), anyList(), anyList()
        )).thenReturn(19L);
        // Relaxed platform: hasPlatforms=false, hasNiches=true, followerMin=10000, followerMax=100000 -> 15 (+7)
        when(metricRepo.countDiscoveryCreators(
            eq(false), anyList(), eq(true), anyList(), eq(10_000L), eq(100_000L),
            eq(""), eq(""), isNull(), any(), eq(false), anyList(), anyList(), anyList()
        )).thenReturn(15L);

        CreatorDiscoveryService service = new CreatorDiscoveryService(campaignRepo, contextRepo, metricRepo, aiClient);
        var suggestions = service.getRelaxationSuggestions(CAMPAIGN_ID);

        assertThat(suggestions).hasSize(3);
        assertThat(suggestions.get(0).getDimension()).isEqualTo("FOLLOWERS");
        assertThat(suggestions.get(0).getAdditionalCount()).isEqualTo(16L);
        assertThat(suggestions.get(1).getDimension()).isEqualTo("NICHE");
        assertThat(suggestions.get(1).getAdditionalCount()).isEqualTo(11L);
        assertThat(suggestions.get(2).getDimension()).isEqualTo("PLATFORM");
        assertThat(suggestions.get(2).getAdditionalCount()).isEqualTo(7L);
    }
}
