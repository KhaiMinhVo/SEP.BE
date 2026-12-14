package com.influencermatch.backend.creator.controller;
import com.influencermatch.backend.common.dto.*;
import com.influencermatch.backend.creator.dto.CreatorClaimDtos.*;
import com.influencermatch.backend.creator.enums.CreatorClaimStatus;
import com.influencermatch.backend.creator.service.CreatorClaimService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
@RestController @RequestMapping("/data/creator-claims") @RequiredArgsConstructor
@Tag(name="Creator Claim Review",description="Admin/Data Manager; private evidence and audited decisions")
@SecurityRequirement(name="BearerAuth")
@PreAuthorize("hasAuthority('REVIEW_CREATOR_CLAIM')")
public class CreatorClaimReviewController {
  private final CreatorClaimService service;
  @GetMapping @Operation(summary="List claims for review")
  public ApiResponse<PageResponse<ClaimResponse>> list(@RequestParam(required=false) CreatorClaimStatus status,
      @RequestParam(required=false) UUID creatorId,@RequestParam(required=false) UUID claimantId,
      @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size,
      @RequestParam(required=false) String q) {
    return ApiResponse.ok(service.search(status,creatorId,claimantId,page,size,q));
  }
  @GetMapping("/{id}") @Operation(summary="Read private claim evidence")
  public ApiResponse<ClaimResponse> detail(@PathVariable UUID id) {return ApiResponse.ok(service.detail(id));}
  @GetMapping("/{id}/evidence/images/{imageId}")
  @Operation(summary="Read a private screenshot attached to a claim")
  public ResponseEntity<byte[]> evidenceImage(@PathVariable UUID id, @PathVariable UUID imageId) {
    var image = service.evidenceImage(id, imageId);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore())
        .contentType(MediaType.parseMediaType(image.contentType()))
        .header("X-Content-Type-Options", "nosniff")
        .header("Content-Security-Policy", "default-src 'none'; sandbox")
        .body(image.bytes());
  }
  @PatchMapping("/{id}/review") @Operation(summary="Approve or reject a pending claim",description="Evidence type, verification note, and reason are required. Approval revalidates any bound cooperation invitation and rejects competing pending claims atomically.")
  public ApiResponse<ClaimResponse> review(@PathVariable UUID id,@Valid @RequestBody ReviewRequest request) {return ApiResponse.ok(service.review(id,request));}
  @PostMapping("/{id}/revoke") @Operation(summary="Revoke approved manual evidence",description="Reason required. Retains ownership if independent valid proof remains; otherwise clears ownership and current references. Preserves all history.")
  public ApiResponse<ClaimResponse> revoke(@PathVariable UUID id,@Valid @RequestBody RevokeRequest request) {return ApiResponse.ok(service.revoke(id,request));}
}
