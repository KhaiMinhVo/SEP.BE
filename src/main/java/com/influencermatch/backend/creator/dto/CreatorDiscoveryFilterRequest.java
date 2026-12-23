package com.influencermatch.backend.creator.dto;

import java.math.BigDecimal;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CreatorDiscoveryFilterRequest {
  private String keyword;
  @jakarta.validation.constraints.PositiveOrZero private Long minFollowers;
  @jakarta.validation.constraints.PositiveOrZero private Long maxFollowers;
  private String platform;
  private String niche;
  private String tier;          // NANO (<10k), MICRO (10k-100k), MACRO (100k-1M), MEGA (>1M)
  @jakarta.validation.constraints.PositiveOrZero private BigDecimal minEr;
  @jakarta.validation.constraints.PositiveOrZero private BigDecimal maxEr;
  private Boolean isClaimed;
  @jakarta.validation.constraints.PositiveOrZero private BigDecimal minFee;
  @jakarta.validation.constraints.PositiveOrZero private BigDecimal maxFee;
  private String sortBy;        // DATABASE_RELEVANCE (legacy SEMANTIC_RELEVANCE alias), BUDGET_FIT, LOWEST_COMPARABLE_FEE
}

