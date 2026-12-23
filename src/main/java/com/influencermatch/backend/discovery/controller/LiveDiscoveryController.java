package com.influencermatch.backend.discovery.controller;

import com.influencermatch.backend.common.dto.ApiResponse;
import com.influencermatch.backend.discovery.dto.DiscoverySearchRequest;
import com.influencermatch.backend.discovery.service.LiveDiscoveryService;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/campaigns") @RequiredArgsConstructor
@PreAuthorize("hasAuthority('SEARCH_CREATOR')")
public class LiveDiscoveryController {
  private final LiveDiscoveryService discovery;

  @PostMapping("/{campaignId}/discovery/jobs")
  public ResponseEntity<ApiResponse<Map<String, Object>>> start(@PathVariable UUID campaignId,
      @RequestHeader("Idempotency-Key") UUID requestId, @jakarta.validation.Valid @RequestBody DiscoverySearchRequest parameters) {
    return ResponseEntity.accepted().body(ApiResponse.ok(discovery.start(campaignId, requestId, parameters)));
  }

  @GetMapping("/{campaignId}/discovery/jobs/{requestId}")
  public ApiResponse<Map<String, Object>> status(@PathVariable UUID campaignId, @PathVariable UUID requestId) {
    return ApiResponse.ok(discovery.status(campaignId, requestId));
  }
}
