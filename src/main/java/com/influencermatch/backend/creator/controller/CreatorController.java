package com.influencermatch.backend.creator.controller;

import com.influencermatch.backend.common.dto.ApiResponse;
import com.influencermatch.backend.creator.client.AiServiceClient;
import com.influencermatch.backend.creator.dto.CreatorDetailResponse;
import com.influencermatch.backend.creator.dto.CreatorListingProjection;
import com.influencermatch.backend.creator.dto.CreatorVectorSearchProjection;
import com.influencermatch.backend.creator.repository.CreatorRepository;
import com.influencermatch.backend.creator.repository.PublicCreatorMetricRepository;
import com.influencermatch.backend.exception.BusinessException;
import com.influencermatch.backend.exception.ErrorCode;
import com.influencermatch.backend.creator.service.CreatorService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/creators")
@RequiredArgsConstructor
@Tag(name = "Creators", description = "Brand-facing Creator Search, Listing, and Data Ingestion")
public class CreatorController {

    private final PublicCreatorMetricRepository metricRepository;
    private final CreatorRepository creatorRepository;
    private final AiServiceClient aiServiceClient;
    private final CreatorService creatorService;

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('VIEW_CREATOR_PROFILE')")
    @Transactional(readOnly = true)
    @Operation(summary = "Get creator profile details", description = "Get full creator profile including metrics, declared profile and evidence-based InfluencerMatch verification.")
    public ResponseEntity<ApiResponse<CreatorDetailResponse>> getCreatorDetail(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.ok(creatorService.getCreatorDetail(id)));
    }

    @GetMapping("/search/semantic")
    @Transactional(readOnly = true)
    @Operation(
        summary = "Semantic Search creators by natural language query",
        description = "Calls Python AI Service (BKAI model) to convert text into a 768-dim vector, then queries PostgreSQL pgvector.")
    public ResponseEntity<ApiResponse<List<CreatorVectorSearchProjection>>> searchSemantic(
        @RequestParam String q,
        @RequestParam(defaultValue = "10") int limit) {
        if (q == null || q.isBlank()) {
            throw new BusinessException(ErrorCode.MALFORMED_REQUEST, "Query string 'q' cannot be empty");
        }
        List<Float> vector = aiServiceClient.getEmbedding(q.trim());
        if (vector.isEmpty()) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "AI Service is unreachable or failed to generate vector");
        }
        int effectiveLimit = Math.max(1, Math.min(limit, 50));
        List<CreatorVectorSearchProjection> results =
            creatorRepository.searchSimilarCreators(vector.toString(), effectiveLimit);
        return ResponseEntity.ok(ApiResponse.ok(results));
    }

    @GetMapping
    @Transactional(readOnly = true)
    @Operation(summary = "List all creators", description = "Get the latest snapshot for each visible creator in the system.")
    public ResponseEntity<ApiResponse<List<CreatorListingProjection.Item>>> getAllCreators() {
        List<CreatorListingProjection.Item> result = metricRepository.findLatestVisibleForListing()
            .stream()
            .map(CreatorListingProjection.Item::from)
            .toList();
        return ResponseEntity.ok(ApiResponse.ok(result));
    }
}
