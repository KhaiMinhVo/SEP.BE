package com.influencermatch.backend.creator.controller;

import com.influencermatch.backend.common.dto.*;
import com.influencermatch.backend.creator.dto.DataQualityDtos.*;
import com.influencermatch.backend.creator.service.DataQualityService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping({"/data/quality", "/data/data-quality", "/admin/data-quality"})
@RequiredArgsConstructor
@Tag(name = "Data Quality", description = "Luồng DM-03: Thẩm định chất lượng Creator cho Data Manager")
@SecurityRequirement(name = "BearerAuth")
@PreAuthorize("hasAuthority('REVIEW_CREATOR_CLASSIFICATION')")
public class DataQualityController {
  private final DataQualityService service;

  @GetMapping("/pending")
  @Operation(summary = "List latest unreviewed KOC/KOL snapshots with low confidence or missing niche")
  public ApiResponse<PageResponse<QualityItem>> pending(@RequestParam(defaultValue = "0") int page,
      @RequestParam(defaultValue = "20") int size) {
    return ApiResponse.ok(service.pending(page, size));
  }

  @PostMapping("/review-statuses")
  public ApiResponse<java.util.List<QualityItem>> reviewStatuses(
      @Valid @RequestBody @jakarta.validation.constraints.Size(max = 100)
      java.util.List<@jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 255) String> names) {
    return ApiResponse.ok(service.reviewStatuses(names));
  }

  @PutMapping("/{id}/approve")
  @Operation(summary = "Approve a pending metric snapshot", description = "id is metricId. Optional niche and creatorType replace current values. Changing KOC/KOL requires a reason. AI confidence is preserved and the decision is audited.")
  public ApiResponse<QualityItem> approve(@PathVariable UUID id, @Valid @RequestBody ApproveRequest request) {
    return ApiResponse.ok(service.approve(id, request));
  }

  @PostMapping("/audit-review/statuses")
  public ApiResponse<java.util.List<QualityItem>> auditReviewStatuses(
      @Valid @RequestBody @jakarta.validation.constraints.Size(min = 1, max = 200)
      java.util.List<@jakarta.validation.constraints.NotNull UUID> creatorIds) {
    return ApiResponse.ok(service.auditReviewStatuses(creatorIds));
  }

  @PutMapping("/creators/{creatorId}/audit-review")
  @Operation(summary = "Save or revise a human decision after content audit",
      description = "Re-review requires expectedQualityReviewedAt from the current status. Snapshot and previous decision must still match; every decision appends an audit entry.")
  public ApiResponse<QualityItem> reviewAuditedCreator(@PathVariable UUID creatorId,
      @Valid @RequestBody AuditReviewRequest request) {
    return ApiResponse.ok(service.reviewAuditedCreator(creatorId, request));
  }

  @PutMapping("/{id}/reject")
  @Operation(summary = "Reject or reclassify a pending metric snapshot", description = "id is metricId. Requires a reason. Allowed types: BRAND, REJECTED, KOC, KOL. Records decision in audit log.")
  public ApiResponse<QualityItem> reject(@PathVariable UUID id, @Valid @RequestBody(required = false) RejectRequest request) {
    return ApiResponse.ok(service.reject(id, request != null ? request : new RejectRequest(null, null)));
  }
}
