package com.influencermatch.backend.creator.metrics;

import com.influencermatch.backend.common.dto.ApiResponse;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/creators/portal/accounts")
@PreAuthorize("hasRole('CREATOR') and hasAuthority('CLAIM_CREATOR_PROFILE')")
public class CreatorChannelMetricsController {
  private final CreatorChannelMetrics metrics;

  @GetMapping("/metrics")
  public ResponseEntity<ApiResponse<List<CreatorChannelMetrics.Channel>>> list() {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(metrics.list()));
  }
}
