package com.influencermatch.backend.cooperation;

import jakarta.validation.constraints.*;
import java.util.*;

public final class ExecutionDtos {
  private ExecutionDtos() {}

  public record Assignment(
      @Min(1) @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
          using = com.influencermatch.backend.collaboration.dto.StrictNumbers.LongValue.class)
      long expectedRevision,
      @Min(1) @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
          using = com.influencermatch.backend.collaboration.dto.StrictNumbers.LongValue.class)
      long proposalRevision) {}

  public record Submission(
      @Min(1)
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using = com.influencermatch.backend.collaboration.dto.StrictNumbers.LongValue.class)
          long expectedRevision,
      @Size(max = 2000) String url,
      String source,
      @Size(max = 2000) String sourceDescription,
      @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
      UUID uploadId) {}

  public record VideoUpload(
      @Min(1) @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
          using = com.influencermatch.backend.collaboration.dto.StrictNumbers.LongValue.class)
      long expectedRevision,
      @NotBlank @Size(max = 255) String fileName,
      @Min(1) @Max(CollaborationVideo.MAX_BYTES)
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using = com.influencermatch.backend.collaboration.dto.StrictNumbers.LongValue.class)
      long sizeBytes) {}

  public record CreateSubmissionComment(
      @NotNull
          @Min(0)
          @Max(86400)
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using =
                  com.influencermatch.backend.collaboration.dto.StrictNumbers.IntegerValue.class)
          Integer timestampSeconds,
      @NotBlank @Size(max = 2000) String content) {}

  public record SubmissionComment(
      UUID id,
      UUID submissionId,
      int timestampSeconds,
      String content,
      String actorRole,
      String authorName,
      java.time.Instant createdAt) {}

  public record Decision(
      @Min(1)
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using = com.influencermatch.backend.collaboration.dto.StrictNumbers.LongValue.class)
          long expectedRevision,
      @Min(1)
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using = com.influencermatch.backend.collaboration.dto.StrictNumbers.LongValue.class)
          long submissionRevision,
      @NotBlank @Pattern(regexp = "APPROVE|REQUEST_CHANGES") String decision,
      @NotNull @Size(max = 50) List<String> completedChecklist,
      @Size(max = 2000) String reason) {}

  public record Publication(
      @Min(1)
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using = com.influencermatch.backend.collaboration.dto.StrictNumbers.LongValue.class)
          long expectedRevision,
      @Min(1)
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using = com.influencermatch.backend.collaboration.dto.StrictNumbers.LongValue.class)
          long submissionRevision,
      @NotBlank @Size(max = 2000) String url,
      @Size(max = 100) String postId,
      @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using =
                  com.influencermatch.backend.collaboration.dto.StrictNumbers.BooleanValue.class)
          boolean acknowledgeException,
      @Size(max = 2000) String exceptionReason) {}

  public record Accept(
      @Min(1)
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using = com.influencermatch.backend.collaboration.dto.StrictNumbers.LongValue.class)
          long expectedRevision,
      @Min(1)
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using = com.influencermatch.backend.collaboration.dto.StrictNumbers.LongValue.class)
          long outcomeRevision) {}

  public record Reopen(
      @Min(1)
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using = com.influencermatch.backend.collaboration.dto.StrictNumbers.LongValue.class)
          long expectedRevision,
      @NotBlank @Size(max = 2000) String reason) {}

  public record FinalReview(
      @Min(1)
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using = com.influencermatch.backend.collaboration.dto.StrictNumbers.LongValue.class)
          long expectedRevision,
      @Min(1)
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using = com.influencermatch.backend.collaboration.dto.StrictNumbers.LongValue.class)
          long outcomeRevision,
      @NotNull
          @Min(1)
          @Max(5)
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using =
                  com.influencermatch.backend.collaboration.dto.StrictNumbers.IntegerValue.class)
          Integer overallRating,
      @NotNull
          @Min(1)
          @Max(5)
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using =
                  com.influencermatch.backend.collaboration.dto.StrictNumbers.IntegerValue.class)
          Integer brandFitRating,
      @NotNull
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using =
                  com.influencermatch.backend.collaboration.dto.StrictNumbers.BooleanValue.class)
          Boolean wouldCollaborateAgain,
      @Size(max = 2000) String note,
      @NotNull @Size(max = 20) List<@NotBlank @Size(max = 100) String> reviewTags) {}

  public record LegacyReview(
      @Min(1)
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using = com.influencermatch.backend.collaboration.dto.StrictNumbers.LongValue.class)
          long expectedRevision,
      @NotNull
          @Min(1)
          @Max(5)
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using =
                  com.influencermatch.backend.collaboration.dto.StrictNumbers.IntegerValue.class)
          Integer overallRating,
      @NotNull
          @Min(1)
          @Max(5)
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using =
                  com.influencermatch.backend.collaboration.dto.StrictNumbers.IntegerValue.class)
          Integer brandFitRating,
      @NotNull
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using =
                  com.influencermatch.backend.collaboration.dto.StrictNumbers.BooleanValue.class)
          Boolean wouldCollaborateAgain,
      @Size(max = 2000) String note,
      @NotNull @Size(max = 20) List<@NotBlank @Size(max = 100) String> reviewTags) {}

  public record PaymentReport(
      @Size(max = 200) String reference,
      @Size(max = 500) String note) {}

  public record PaymentConfirmation(
      @NotNull
          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
              using =
                  com.influencermatch.backend.collaboration.dto.StrictNumbers.BooleanValue.class)
          Boolean received,
      @Size(max = 500) String note) {}
}
