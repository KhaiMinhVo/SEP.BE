package com.influencermatch.backend.creator.controller;

import com.influencermatch.backend.common.dto.ApiResponse;
import com.influencermatch.backend.creator.dto.CreatorIngestionRequest;
import com.influencermatch.backend.creator.dto.CreatorIngestionResponse;
import com.influencermatch.backend.creator.service.CreatorIngestionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/creators")
@RequiredArgsConstructor
@lombok.extern.slf4j.Slf4j
@Tag(name = "Creators", description = "Brand-facing Creator Search, Listing, and Data Ingestion")
public class CreatorIngestionController {

  private final CreatorIngestionService ingestionService;

  @PostMapping("/ingest")
  @PreAuthorize("hasAuthority('SERVICE_INGEST_CREATOR')")
  @Operation(
      summary = "Ingest creator data",
      description = "Service-only; requires X-Service-Key, not a user JWT",
      security = @SecurityRequirement(name = "CreatorServiceKey"))
  public ResponseEntity<ApiResponse<CreatorIngestionResponse>> ingestCreatorData(
      @RequestBody CreatorIngestionRequest request) {
    long started = System.nanoTime();
    log.info("Creator ingest start run={} platform={} externalId={}",
        request.getCrawlRunId(), request.getPlatform(), request.getExternalId());
    try {
      CreatorIngestionResponse response = ingestionService.ingestCreatorData(request);
      // The transactional service has returned through its proxy: commit has completed here.
      log.info("Creator ingest completed run={} status={} creator={} metric={} elapsedMs={}",
          request.getCrawlRunId(), response.getStatus(), response.getCreatorId(), response.getMetricId(),
          (System.nanoTime() - started) / 1_000_000);
      return ResponseEntity.ok(ApiResponse.ok(response));
    } catch (RuntimeException failure) {
      log.warn("Creator ingest failed run={} error={} elapsedMs={}", request.getCrawlRunId(),
          failure.getClass().getSimpleName(), (System.nanoTime() - started) / 1_000_000);
      throw failure;
    }
  }
}
