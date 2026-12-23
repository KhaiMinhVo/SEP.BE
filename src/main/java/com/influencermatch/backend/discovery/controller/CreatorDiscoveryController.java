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

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@RestController
@RequestMapping("/campaigns")
@RequiredArgsConstructor
@Tag(name = "Creator Discovery", description = "Discovery pipeline for finding creators for a specific campaign")
public class CreatorDiscoveryController {

    private final CreatorDiscoveryService discoveryService;

    private static final long CACHE_TTL_MS = 60_000L;
    private static final int CACHE_MAX_ENTRIES = 200;

    private record CacheEntry<T>(T value, long expiresAt) {
        boolean isValid() { return System.currentTimeMillis() < expiresAt; }
    }

    private final ConcurrentHashMap<String, CacheEntry<Page<Map<String, Object>>>> discoveryCache =
        new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CacheEntry<List<RelaxationSuggestion>>> relaxationCache =
        new ConcurrentHashMap<>();

    private static <T> T getCached(ConcurrentHashMap<String, CacheEntry<T>> cache, String key) {
        CacheEntry<T> entry = cache.get(key);
        if (entry == null) return null;
        if (!entry.isValid()) {
            cache.remove(key, entry);
            return null;
        }
        return entry.value();
    }

    private static <T> void putCached(ConcurrentHashMap<String, CacheEntry<T>> cache, String key, T value) {
        if (cache.size() >= CACHE_MAX_ENTRIES) {
            cache.clear();
        }
        cache.put(key, new CacheEntry<>(value, System.currentTimeMillis() + CACHE_TTL_MS));
    }

    @GetMapping("/{campaignId}/discovery")
    @org.springframework.security.access.prepost.PreAuthorize("hasAuthority('SEARCH_CREATOR')")
    @Transactional(readOnly = true)
    @Operation(summary = "Discover creators for campaign", description = "Retrieves exact campaign matches first. If fewer than five exist, progressively expands campaign location, follower range and related topics. Explicit UI filters, platforms and data quality remain mandatory. Expanded results disclose isSimilarFallback and expansionReasons. Four-Memory/TOPSIS scoring runs separately on the shortlist.")
    public ResponseEntity<ApiResponse<Page<Map<String, Object>>>> discoverCreators(
            @PathVariable UUID campaignId,
            @ParameterObject @jakarta.validation.Valid @ModelAttribute DiscoverySearchRequest searchRequest) {
            
        // Validate page size to prevent Spring Data JPA IllegalArgumentException
        if (searchRequest.getSize() == null || searchRequest.getSize() < 1) {
            searchRequest.setSize(50);
        }
        if (searchRequest.getPage() == null || searchRequest.getPage() < 0) {
            searchRequest.setPage(0);
        }

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String actorKey = (auth != null && auth.isAuthenticated() && auth.getPrincipal() != null)
            ? String.valueOf(auth.getPrincipal()) : null;
        String cacheKey = actorKey == null ? null
            : actorKey + "|" + campaignId + "|" + searchRequest.getScope() + "|" + searchRequest.getRelaxDimension() + "|"
                + searchRequest.getKeyword() + "|" + searchRequest.getNiche() + "|" + searchRequest.getPlatform() + "|"
                + searchRequest.getMinFollowers() + "|" + searchRequest.getMaxFollowers() + "|"
                + searchRequest.getMinEr() + "|" + searchRequest.getSortBy() + "|"
                + searchRequest.getPage() + "|" + searchRequest.getSize();
        if (cacheKey != null) {
            Page<Map<String, Object>> cached = getCached(discoveryCache, cacheKey);
            if (cached != null) {
                return ResponseEntity.ok(ApiResponse.ok(cached));
            }
        }

        Page<HybridDiscoveryCreatorProjection> pool = discoveryService.discoverCreators(campaignId, searchRequest);
        
        Page<Map<String, Object>> result = pool.map(CreatorDiscoveryController::toCard);
        if (cacheKey != null) {
            putCached(discoveryCache, cacheKey, result);
        }
        return ResponseEntity.ok(ApiResponse.ok(result));
    }

    @GetMapping("/{campaignId}/discovery/relaxation-suggestions")
    @org.springframework.security.access.prepost.PreAuthorize("hasAuthority('SEARCH_CREATOR')")
    @Transactional(readOnly = true)
    @Operation(summary = "Get constraint relaxation suggestions", description = "Computes exact non-overlapping candidate additions when relaxing campaign follower range, niche, or platform without modifying the campaign.")
    public ResponseEntity<ApiResponse<java.util.List<RelaxationSuggestion>>> getRelaxationSuggestions(
            @PathVariable UUID campaignId) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String actorKey = (auth != null && auth.isAuthenticated() && auth.getPrincipal() != null)
            ? String.valueOf(auth.getPrincipal()) : null;
        String key = actorKey == null ? null : actorKey + "|" + campaignId;
        if (key != null) {
            List<RelaxationSuggestion> cached = getCached(relaxationCache, key);
            if (cached != null) {
                return ResponseEntity.ok(ApiResponse.ok(cached));
            }
        }
        List<RelaxationSuggestion> result = discoveryService.getRelaxationSuggestions(campaignId);
        if (key != null) {
            putCached(relaxationCache, key, result);
        }
        return ResponseEntity.ok(ApiResponse.ok(result));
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
