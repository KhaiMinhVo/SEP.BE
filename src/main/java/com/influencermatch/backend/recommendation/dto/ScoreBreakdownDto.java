package com.influencermatch.backend.recommendation.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ScoreBreakdownDto {
  private Double m1Score;
  private Double m2Score;
  private Double m3Score;
  private Double m4Score;
  private Double followerScore;
  private Double engagementScore;
  private Double semanticMatchScore;
  private Double nicheMatchScore;
  private Double finalScore;

  // SP-01: M1 R/T/K & Coverage Metadata
  @Builder.Default
  private String m1Availability = "UNAVAILABLE";
  private Double rScore;
  private Double tScore;
  private Double kScore;
  private String rAvailability;
  private String tAvailability;
  private String kAvailability;
  private Integer eligibleEvaluatedCollaborations;
  private Integer distinctBrandCount;
  private Double maxBrandShare;
  private java.util.List<String> m1EvidenceWarnings;

  // SP-01: M4 Evidence Hierarchy Metadata
  private Double m4LearnedScore;
  private Double m4ExplicitScore;
  private Double m4EffectiveScore;
  @Builder.Default
  private String m4Source = "EXPLICIT_FALLBACK";

  // SP-01: Confidence Score & Tier
  private Double confidenceScore;
  private String confidenceTier;

  @com.fasterxml.jackson.annotation.JsonProperty("rScore")
  public Double getRScore() { return rScore; }
  @com.fasterxml.jackson.annotation.JsonProperty("rScore")
  public void setRScore(Double value) { this.rScore = value; }

  @com.fasterxml.jackson.annotation.JsonProperty("rAvailability")
  public String getRAvailability() { return rAvailability; }
  @com.fasterxml.jackson.annotation.JsonProperty("rAvailability")
  public void setRAvailability(String value) { this.rAvailability = value; }

  @com.fasterxml.jackson.annotation.JsonProperty("tScore")
  public Double getTScore() { return tScore; }
  @com.fasterxml.jackson.annotation.JsonProperty("tScore")
  public void setTScore(Double value) { this.tScore = value; }

  @com.fasterxml.jackson.annotation.JsonProperty("tAvailability")
  public String getTAvailability() { return tAvailability; }
  @com.fasterxml.jackson.annotation.JsonProperty("tAvailability")
  public void setTAvailability(String value) { this.tAvailability = value; }

  @com.fasterxml.jackson.annotation.JsonProperty("kScore")
  public Double getKScore() { return kScore; }
  @com.fasterxml.jackson.annotation.JsonProperty("kScore")
  public void setKScore(Double value) { this.kScore = value; }

  @com.fasterxml.jackson.annotation.JsonProperty("kAvailability")
  public String getKAvailability() { return kAvailability; }
  @com.fasterxml.jackson.annotation.JsonProperty("kAvailability")
  public void setKAvailability(String value) { this.kAvailability = value; }
}
