package com.influencermatch.backend.discovery.controller;

import com.influencermatch.backend.common.dto.ApiResponse;
import com.influencermatch.backend.discovery.dto.DiscoverySearchRequest;
import com.influencermatch.backend.discovery.dto.HybridDiscoveryCreatorProjection;
import com.influencermatch.backend.discovery.dto.RelaxationSuggestion;
import com.influencermatch.backend.discovery.service.CreatorDiscoveryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/campaigns")
@RequiredArgsConstructor
@Tag(name = "Creator Discovery", description = "Discovery pipeline for finding creators for a specific campaign")
public class CreatorDiscoveryController {

    private final CreatorDiscoveryService discoveryService;

    @GetMapping("/{campaignId}/discovery")
    @org.springframework.security.access.prepost.PreAuthorize("hasAuthority('SEARCH_CREATOR')")
    @Transactional(readOnly = true)
    @Operation(summary = "Discover creators for campaign", description = "Retrieves exact campaign matches first. If fewer than five exist, progressively expands campaign location, follower range and related topics. Explicit UI filters, platforms and data quality remain mandatory. Expanded results disclose isSimilarFallback and expansionReasons. Four-Memory/TOPSIS scoring runs separately on the shortlist.")
    public ResponseEntity<ApiResponse<Page<Map<String, Object>>>> discoverCreators(
            @PathVariable UUID campaignId,
            @ParameterObject @ModelAttribute DiscoverySearchRequest searchRequest) {
            
        // Validate page size to prevent Spring Data JPA IllegalArgumentException
        if (searchRequest.getSize() == null || searchRequest.getSize() < 1) {
            searchRequest.setSize(50);
        }
        if (searchRequest.getPage() == null || searchRequest.getPage() < 0) {
            searchRequest.setPage(0);
        }
            
        Page<HybridDiscoveryCreatorProjection> pool = discoveryService.discoverCreators(campaignId, searchRequest);
        
        Page<Map<String, Object>> result = pool.map(CreatorDiscoveryController::toCard);
        return ResponseEntity.ok(ApiResponse.ok(result));
    }

    @GetMapping("/{campaignId}/discovery/relaxation-suggestions")
    @org.springframework.security.access.prepost.PreAuthorize("hasAuthority('SEARCH_CREATOR')")
    @Transactional(readOnly = true)
    @Operation(summary = "Get constraint relaxation suggestions", description = "Computes exact non-overlapping candidate additions when relaxing campaign follower range, niche, or platform without modifying the campaign.")
    public ResponseEntity<ApiResponse<java.util.List<RelaxationSuggestion>>> getRelaxationSuggestions(
            @PathVariable UUID campaignId) {
        return ResponseEntity.ok(ApiResponse.ok(discoveryService.getRelaxationSuggestions(campaignId)));
    }

    public static Map<String, Object> toCard(HybridDiscoveryCreatorProjection p) {
            Map<String, Object> map = new HashMap<>();
            map.put("id", p.getId());
            map.put("creatorId", p.getCreatorId());
            map.put("masterId", p.getMasterId());
            map.put("claimStatus", p.getClaimStatus());
            map.put("userName", p.getUserName());
            map.put("displayName", p.getDisplayName());
            map.put("platform", p.getPlatform());
            map.put("avatarUrl", p.getAvatarUrl());
            map.put("profileUrl", p.getProfileUrl());
            map.put("location", p.getLocation());
            map.put("isSimilarFallback", p.getIsSimilarFallback());
            map.put("expansionReasons", p.getExpansionReasons());
            map.put("campaignEligibility", p.getCampaignEligibility());
            map.put("eligibilityReasons", p.getEligibilityReasons());
            map.put("discoveryScope", p.getDiscoveryScope());
            map.put("reason", com.influencermatch.backend.discovery.dto.ExpandedDiscoveryCreator.describe(p.getExpansionReasons()));
            map.put("followers", p.getFollowers());
            map.put("avgViews", p.getAvgViews());
            map.put("avgLikes", p.getAvgLikes());
            map.put("niche", p.getNiche());
            map.put("category", p.getCategory());
            map.put("engagementRate", p.getEngagementRate());
            map.put("contentSummary", p.getContentSummary());
            map.put("bio", p.getBio());
            map.put("freshnessStatus", p.getFreshnessStatus());
            map.put("collectedAt", p.getCollectedAt());
            map.put("observedAt", p.getObservedAt());
            
            // Điểm số xếp hạng Hybrid
            map.put("searchRank", p.getHybridScore());
            map.put("retrievalMethod", p.getRetrievalMethod());
            map.put("retrievalSimilarity", p.getSemanticScore());
            map.put("aiScoreAvailable", false);
            map.put("discoveryPolicyVersion", "progressive-v4");
            map.put("semanticScore", null);
            map.put("ftsScore", p.getFtsScore());
            map.put("hybridScore", null);
            map.put("matchScore", null);
            map.put("score", null);
            map.put("finalScore", null);
            return map;
    }
}
