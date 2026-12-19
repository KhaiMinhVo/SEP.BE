package com.influencermatch.backend.creator.controller;

import com.influencermatch.backend.common.dto.ApiResponse;
import com.influencermatch.backend.creator.dto.CreatorCollectionRequestBody;
import com.influencermatch.backend.creator.dto.CreatorCollectionRequestResponse;
import com.influencermatch.backend.creator.service.CreatorCollectionRequestService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/campaigns/{campaignId}/creator-collection-requests")
public class CreatorCollectionRequestController {
  private final CreatorCollectionRequestService service;

  @PostMapping
  @PreAuthorize("hasAuthority('REQUEST_CREATOR_REFRESH')")
  public ResponseEntity<ApiResponse<CreatorCollectionRequestResponse>> request(
      @PathVariable UUID campaignId,
      @RequestHeader("Idempotency-Key") UUID requestId,
      @Valid @RequestBody CreatorCollectionRequestBody body) {
    var result = service.request(campaignId, requestId, body.platform(), body.profileUrl());
    return ResponseEntity.status(result.status().equals("FOUND") ? HttpStatus.OK : HttpStatus.ACCEPTED)
        .body(ApiResponse.ok(result));
  }

  @GetMapping
  @PreAuthorize("hasAuthority('REQUEST_CREATOR_REFRESH')")
  public ApiResponse<List<CreatorCollectionRequestResponse>> list(@PathVariable UUID campaignId) {
    return ApiResponse.ok(service.list(campaignId));
  }
}
