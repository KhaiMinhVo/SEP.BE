package com.influencermatch.backend.creator.controller;
import com.influencermatch.backend.common.dto.*;
import com.influencermatch.backend.creator.dto.CreatorClaimDtos.*;
import com.influencermatch.backend.creator.enums.CreatorClaimStatus;
import com.influencermatch.backend.creator.service.CreatorClaimService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
@RestController @RequiredArgsConstructor @Tag(name="Creator Claims")
@SecurityRequirement(name="BearerAuth")
public class CreatorClaimController {
  private final CreatorClaimService service;
  @GetMapping("/creator-claims/channels/lookup")
  @PreAuthorize("hasRole('CREATOR') and hasAuthority('CLAIM_CREATOR_PROFILE')")
  @Operation(summary="Find an existing unclaimed channel by platform and exact username or channel ID",
      description="Active email-verified Creators only. Returns at most 20 public channel matches. Choosing a channel does not grant ownership.")
  public ResponseEntity<ApiResponse<List<ClaimChannel>>> lookupChannels(
      @RequestParam String platform, @RequestParam String q) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore())
        .body(ApiResponse.ok(service.lookupChannels(platform, q)));
  }

  @PostMapping(value="/creators/{id}/claim", consumes=MediaType.APPLICATION_JSON_VALUE)
  @PreAuthorize("hasAuthority('CLAIM_CREATOR_PROFILE')")
  @Operation(summary="Submit channel ownership evidence",description="Creates a PENDING claim. With a cooperation invitation token, the channel must belong to the active invitation. Evidence is private and URLs are not fetched.")
  public ResponseEntity<ApiResponse<ClaimResponse>> claim(@PathVariable UUID id,@Valid @RequestBody ClaimRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(service.claim(id,request)));
  }
  @PostMapping(value="/creators/{id}/claim", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
  @PreAuthorize("hasAuthority('CLAIM_CREATOR_PROFILE')")
  @Operation(summary="Submit private screenshots and optional evidence links in one claim")
  public ResponseEntity<ApiResponse<ClaimResponse>> claimWithImages(@PathVariable UUID id,
      @Valid @RequestPart("claim") ClaimRequest request, @RequestPart("images") List<MultipartFile> images) {
    return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(service.claim(id, request, images)));
  }
  @GetMapping("/creator-claims/me") @PreAuthorize("hasAuthority('VIEW_OWN_CREATOR_CLAIM')")
  @Operation(summary="Read my claims")
  public ApiResponse<PageResponse<ClaimResponse>> mine(@RequestParam(required=false) CreatorClaimStatus status,
      @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) {
    return ApiResponse.ok(service.mine(status,page,size));
  }
}
