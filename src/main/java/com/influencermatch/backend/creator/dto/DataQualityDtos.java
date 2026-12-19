package com.influencermatch.backend.creator.dto;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

public final class DataQualityDtos {
  private DataQualityDtos() {}

  public record ApproveRequest(
      @Size(max = 120) @Pattern(regexp = "(?s).*\\S.*", message = "Niche must not be blank") String niche,
      @Pattern(regexp = "KOC|KOL", message = "Invalid creator classification") String creatorType,
      @Size(max = 255) String reason) {
    public ApproveRequest(String niche) { this(niche, null, null); }
    public ApproveRequest {
      niche = niche == null ? null : niche.trim();
      creatorType = creatorType == null ? null : creatorType.trim().toUpperCase(java.util.Locale.ROOT);
      reason = reason == null ? null : reason.trim();
    }
  }

  public record RejectRequest(
      @NotBlank @Size(max = 255) String reason,
      @Pattern(regexp = "REJECTED|BRAND|KOC|KOL", message = "Invalid review classification") String reclassifiedType) {
    public RejectRequest {
      reason = reason == null ? null : reason.trim();
      reclassifiedType = reclassifiedType == null ? null : reclassifiedType.trim().toUpperCase();
    }
  }

  public record QualityItem(UUID metricId, UUID creatorId, String platform, String userName,
      String displayName, String profileUrl, String niche, String contentSummary,
      BigDecimal dataConfidence, LocalDateTime collectedAt, UUID qualityReviewedBy,
      LocalDateTime qualityReviewedAt, String creatorType, AuditImpact auditImpact, DataCompleteness dataCompleteness) {
    public QualityItem(UUID metricId, UUID creatorId, String platform, String userName,
        String displayName, String profileUrl, String niche, String contentSummary,
        BigDecimal dataConfidence, LocalDateTime collectedAt, UUID qualityReviewedBy,
        LocalDateTime qualityReviewedAt, String creatorType) {
      this(metricId, creatorId, platform, userName, displayName, profileUrl, niche, contentSummary,
          dataConfidence, collectedAt, qualityReviewedBy, qualityReviewedAt, creatorType, null, null);
    }
    public QualityItem(UUID metricId, UUID creatorId, String platform, String userName,
        String displayName, String profileUrl, String niche, String contentSummary,
        BigDecimal dataConfidence, LocalDateTime collectedAt, UUID qualityReviewedBy,
        LocalDateTime qualityReviewedAt, String creatorType, AuditImpact auditImpact) {
      this(metricId, creatorId, platform, userName, displayName, profileUrl, niche, contentSummary,
          dataConfidence, collectedAt, qualityReviewedBy, qualityReviewedAt, creatorType, auditImpact, null);
    }
  }

  public record CompletenessField(String key, String label, boolean present, String detail) {}
  public record DataCompleteness(int presentCount, int totalCount, int percent, java.util.List<CompletenessField> fields) {}
  public record AuditImpact(boolean discoveryEligible, String visibilityReason, AuditDecision decision) {}
  public record AuditDecision(String action, String reason, UUID reviewedBy, LocalDateTime reviewedAt,
      String beforeType, String beforeNiche, Boolean beforeEligible, Boolean afterEligible) {}
  public record AuditReviewSnapshot(QualityItem profile, boolean discoveryEligible) {}

  public record AuditReviewRequest(
      @NotNull UUID expectedMetricId,
      @NotNull LocalDateTime expectedCollectedAt,
      @NotBlank @Pattern(regexp = "KEEP|EXCLUDE") String action,
      @NotBlank @Size(max = 255) String reason,
      @NotBlank @Pattern(regexp = "KOC|KOL|BRAND|REJECTED") String creatorType,
      @Size(max = 120) String niche,
      LocalDateTime expectedQualityReviewedAt) {
    public AuditReviewRequest(UUID expectedMetricId, LocalDateTime expectedCollectedAt,
        String action, String reason, String creatorType, String niche) {
      this(expectedMetricId, expectedCollectedAt, action, reason, creatorType, niche, null);
    }
  }
}
