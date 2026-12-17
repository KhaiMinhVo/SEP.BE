package com.influencermatch.backend.recommendation.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FeeEstimateDto {
  private FeeEstimateSource source;
  private Long estimatedFeeVnd;
  private Long minFeeVnd;
  private Long maxFeeVnd;
  private Long unitFeeVnd;
  private Integer quantity;
  private String deliverableSummary;
  private Boolean assumedSingleDeliverable;
  private String benchmarkLevel; // SPECIFIC | GENERAL | null
  private String pricingConfidence; // HIGH | MEDIUM | LOW | null
  private String basis;
}
