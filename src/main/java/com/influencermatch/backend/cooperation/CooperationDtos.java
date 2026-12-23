package com.influencermatch.backend.cooperation;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

public final class CooperationDtos {
  private CooperationDtos() {}

  public record Create(@NotEmpty @Size(max = 100) List<@NotNull UUID> relationshipIds, UUID recommendationRunId) {
    public Create(List<UUID> relationshipIds) { this(relationshipIds, null); }
  }

  public record Deliverable(
      @NotNull UUID creatorId,
      @NotBlank @Size(max = 100) String contentType,
      @Min(1)
          @Max(100)
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using =
                  com.influencermatch.backend.collaboration.dto.StrictNumbers.IntegerValue.class)
          int quantity,
      @NotNull Instant dueAt,
      @NotEmpty @Size(max = 50) List<@NotBlank @Size(max = 500) String> acceptanceChecklist,
      @NotNull
          @Min(0)
          @Max(10)
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using =
                  com.influencermatch.backend.collaboration.dto.StrictNumbers.IntegerValue.class)
          Integer maxRevisionRounds) {
    public Deliverable(UUID creatorId, String contentType, int quantity) {
      this(creatorId, contentType, quantity, null, null, null);
    }
  }

  public record Kpi(
      @NotNull @Pattern(regexp = "VIEWS|CLICKS|LIKES|COMMENTS|SHARES") String type,
      @NotNull @Min(1) @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
          using = com.influencermatch.backend.collaboration.dto.StrictNumbers.LongValue.class) Long target) {}

  public record Proposal(
      @Min(1) long expectedRevision,
      @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 17, fraction = 2)
          BigDecimal fee,
      @NotNull @Pattern(regexp = "VND") String currency,
      @NotEmpty @Size(max = 100) List<@Valid Deliverable> deliverables,
      @NotBlank @Size(max = 4000) String terms,
      @Pattern(regexp = "VIEWS|CLICKS|LIKES|COMMENTS|SHARES") String kpiType,
      @Min(1)
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using = com.influencermatch.backend.collaboration.dto.StrictNumbers.LongValue.class)
          Long kpiTarget, @Size(max=64) String recipientVersion,
      @Size(max=5) List<@NotNull @Valid Kpi> kpis) {
    public Proposal(long revision, BigDecimal fee, String currency, List<Deliverable> items,
        String terms, String type, Long target, String version) {
      this(revision, fee, currency, items, terms, type, target, version, null);
    }
    public Proposal(long revision, BigDecimal fee, String currency, List<Deliverable> items,
        String terms, String type, Long target) {
      this(revision, fee, currency, items, terms, type, target, null);
    }
    public Proposal(
        long expectedRevision,
        BigDecimal fee,
        String currency,
        List<Deliverable> deliverables,
        String terms) {
      this(expectedRevision, fee, currency, deliverables, terms, null, null);
    }
  }

  public record Revision(@Min(1) long expectedRevision) {}

  public record Send(@Min(1) long expectedRevision,
      @Pattern(regexp = "PORTAL_EMAIL|PORTAL_ONLY|EMAIL_ONLY|MANUAL_LINK") String deliveryMethod,
      UUID signedDocumentId, @Size(max=64) String recipientVersion) {
    public Send(long revision, String method, UUID document) { this(revision, method, document, null); }
    public Send(long expectedRevision) { this(expectedRevision, null, null); }
    public Send(long expectedRevision, String deliveryMethod) { this(expectedRevision, deliveryMethod, null); }
  }

  public record Confirm(
      @Min(1) long expectedRevision,
      @NotBlank @Pattern(regexp = "PORTAL|EXTERNAL") String agreementSource,
      Instant agreedAt,
      @Size(max = 100) String evidenceSource,
      @Size(max = 2000) String evidenceUrl,
      @Size(max = 2000) String evidenceDescription,
      @Pattern(regexp = "NONE|DOCUMENT_REQUIRED|VERIFIED_SIGNATURE_REQUIRED") String contractPolicy) {
    public Confirm(long expectedRevision, String agreementSource, Instant agreedAt, String evidenceSource,
        String evidenceUrl, String evidenceDescription) {
      this(expectedRevision, agreementSource, agreedAt, evidenceSource, evidenceUrl, evidenceDescription, null);
    }
  }

  public record Cancel(@Min(1) long expectedRevision, @NotBlank @Size(max = 1000) String reason) {}

  public record Budget(
      @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 17, fraction = 2)
          BigDecimal totalBudget,
      @Pattern(regexp = "VND") @NotNull String currency) {}

  public record Batch(
      @NotEmpty @Size(max = 100) List<@NotNull UUID> creatorIds, @Size(max = 2000) String notes) {}

  public record ConnectRequest(
      @Min(1) long expectedRevision,
      @Pattern(regexp = "PORTAL_EMAIL|PORTAL_ONLY|EMAIL_ONLY|MANUAL_LINK") String deliveryMethod,
      @Size(max = 1000) String message, @Size(max=64) String recipientVersion) {
    public ConnectRequest(long revision, String method, String message) { this(revision, method, message, null); }
  }

  public record ConnectResponse(
      @Min(1) long expectedRevision,
      @NotBlank @Pattern(regexp = "INTERESTED|DECLINED") String response,
      @Size(max = 1000) String note) {}

  public record ProposeAndSend(
      @Valid @NotNull Proposal proposal,
      @Pattern(regexp = "PORTAL_EMAIL|PORTAL_ONLY|EMAIL_ONLY|MANUAL_LINK") String deliveryMethod) {}
}
