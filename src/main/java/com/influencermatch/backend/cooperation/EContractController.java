package com.influencermatch.backend.cooperation;

import com.influencermatch.backend.common.dto.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
class EContractController {
  private static final String BASE = "/collaborations/{id}/econtract";
  private final EContractWorkflow workflow;

  record Fields(@Min(1) long revision, @NotNull @Size(max=12) Map<String,String> fields) {}
  record Revision(@Min(1) long revision) {}
  record Sign(@Min(1) long revision, @NotNull UUID attemptId) {}

  @GetMapping("/me/contract-profile")
  ResponseEntity<?> ownProfile() {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(workflow.ownProfile()));
  }

  @PutMapping("/me/contract-profile")
  ApiResponse<?> ownProfile(@RequestBody Map<String,String> fields) {
    return ApiResponse.ok(workflow.saveOwnProfile(fields));
  }

  @GetMapping(BASE)
  ResponseEntity<?> detail(@PathVariable UUID id) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore())
        .body(ApiResponse.ok(workflow.detail(id).orElse(null)));
  }

  @PutMapping(BASE + "/party")
  ApiResponse<?> update(@PathVariable UUID id,@Valid @RequestBody Fields body) {
    return ApiResponse.ok(workflow.update(id,body.revision(),body.fields()));
  }

  @PostMapping(BASE + "/draft")
  ApiResponse<?> draft(@PathVariable UUID id,@Valid @RequestBody Revision body) {
    workflow.prepare(id,body.revision());
    return ApiResponse.ok(workflow.refresh(id));
  }

  @PostMapping(BASE + "/refresh")
  ApiResponse<?> refresh(@PathVariable UUID id) { return ApiResponse.ok(workflow.refresh(id)); }

  record SendOtp(@NotNull UUID attemptId) {}
  record VerifyOtp(@NotNull UUID attemptId, @NotNull @Pattern(regexp="[0-9]{6}") String code) {
    @Override public String toString() { return "VerifyOtp[redacted]"; }
  }

  @PostMapping(BASE + "/otp/send")
  ApiResponse<?> sendOtp(@PathVariable UUID id, @Valid @RequestBody SendOtp body) {
    workflow.challenge(id,body.attemptId(),null);
    return ApiResponse.ok(workflow.detail(id).orElseThrow());
  }

  @PostMapping(BASE + "/otp/verify")
  ResponseEntity<?> verifyOtp(@PathVariable UUID id, @Valid @RequestBody VerifyOtp body) {
    var status = workflow.challenge(id,body.attemptId(),body.code());
    if (status.otp() != null) {
      // The failed-attempt counter has committed before the HTTP error is returned.
      var rejected = ApiResponse.ok(status);
      return ResponseEntity.status("LOCKED".equals(status.otp().otpStatus()) ? 429 : 422)
          .cacheControl(CacheControl.noStore()).body(new ApiResponse<>(false,status,rejected.meta()));
    }
    // Commit verification before contacting the provider. Polling can safely retry finalization.
    if (status.creatorOtpVerified()) {
      try { return ResponseEntity.ok(ApiResponse.ok(workflow.refresh(id))); }
      catch (com.influencermatch.backend.exception.BusinessException unavailable) {
        if (unavailable.code() != com.influencermatch.backend.exception.ErrorCode.ECONTRACT_UNAVAILABLE) throw unavailable;
      }
    }
    return ResponseEntity.ok(ApiResponse.ok(status));
  }

  @GetMapping(BASE + "/draft/{attempt}/file")
  ResponseEntity<byte[]> preview(@PathVariable UUID id,@PathVariable UUID attempt) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PDF)
        .header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=hop-dong.pdf")
        .body(workflow.preview(id,attempt));
  }

  @GetMapping(BASE + "/document")
  ResponseEntity<byte[]> signingPreview(@PathVariable UUID id) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PDF)
        .body(workflow.signingPreview(id));
  }

  @PostMapping(BASE + "/decline")
  ApiResponse<?> decline(@PathVariable UUID id) { return ApiResponse.ok(workflow.decline(id)); }

  @PostMapping(BASE + "/submit")
  ApiResponse<?> submit(@PathVariable UUID id,@Valid @RequestBody Sign body) {
    workflow.begin(id,body.revision(),body.attemptId());
    return ApiResponse.ok(workflow.refresh(id));
  }

  @PostMapping(BASE + "/release")
  ApiResponse<?> release(@PathVariable UUID id) { return ApiResponse.ok(workflow.release(id)); }

  @PostMapping(BASE + "/signing-link")
  ResponseEntity<?> sign(@PathVariable UUID id) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore())
        .body(ApiResponse.ok(Map.of("url", workflow.signingLink(id))));
  }

  @PostMapping(BASE + "/void")
  ApiResponse<?> cancel(@PathVariable UUID id) { return ApiResponse.ok(workflow.cancel(id)); }

  @PostMapping(value="/webhooks/econtract",consumes=MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<Void> event(@RequestBody byte[] body,
      @RequestHeader(value="X-Econtract-Signature",required=false) String signature) {
    workflow.event(body,signature);
    return ResponseEntity.noContent().build();
  }
}
