package com.influencermatch.backend.recommendation.dto;

import java.util.List;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RecommendationPreflightDto {
    private UUID campaignId;
    private int totalCandidates;
    private int eligibleCount;
    private int pendingDataCount;
    private int ineligibleCount;
    private List<CandidatePreflightItem> items;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CandidatePreflightItem {
        private UUID creatorId;
        private String creatorName;
        private String platform;
        private String status; // ELIGIBLE | PENDING_VERIFICATION | INELIGIBLE
        private List<String> reasons;
    }
}
