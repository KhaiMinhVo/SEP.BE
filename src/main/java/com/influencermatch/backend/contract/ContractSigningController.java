package com.influencermatch.backend.contract;

import com.influencermatch.backend.common.dto.ApiResponse;
import com.influencermatch.backend.exception.ForbiddenException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class ContractSigningController {
  private final ContractService service;
  private final ContractWrites writes;
  public record Invite(long expectedVersion,@NotBlank String method,@Email String email) {}
  public record Sign(long expectedVersion,@Pattern(regexp="[0-9]{6}") @NotNull String code) {}
  public record Link(@NotBlank @Size(max=128) String token) {}
  public record Verify(@NotBlank @Size(max=128) String token,@NotNull @Pattern(regexp="[0-9]{6}") String code) {}
  public record Version(long expectedVersion) {}

  @PostMapping("/collaborations/{collaboration}/contracts/{id}/send")
  public ApiResponse<?> invite(@PathVariable UUID collaboration,@PathVariable UUID id,@RequestHeader("Idempotency-Key") String key,@Valid @RequestBody Invite input) throws IOException {
    return ApiResponse.ok(writes.run("invite:"+collaboration+":"+id,key,input,()->service.invite(collaboration,id,input.expectedVersion(),input.method(),input.email())));
  }
  @PostMapping("/contracts/{id}/otp")
  public void code(@PathVariable UUID id) { service.portalCode(id); }
  @PostMapping("/contracts/{id}/sign")
  public void sign(@PathVariable UUID id,@RequestHeader("Idempotency-Key") String key,@Valid @RequestBody Sign input) throws IOException {
    if (!writes.run("sign:"+id,key,input.expectedVersion(),()->service.portalSign(id,input.expectedVersion(),input.code())).asBoolean()) throw new ForbiddenException("Invalid or expired OTP");
  }

  @GetMapping("/contracts/guest/preview")
  public ResponseEntity<?> preview(@RequestParam String token) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(service.preview(token)));
  }
  @PostMapping("/contracts/guest/otp")
  public void send(@Valid @RequestBody Link link) { service.guestCode(link.token()); }
  @PostMapping("/contracts/guest/verify-otp")
  public ResponseEntity<?> verify(@Valid @RequestBody Verify input) {
    String session=service.verifyGuest(input.token(),input.code());
    if (session==null) throw new ForbiddenException("Invalid or expired OTP");
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(Map.of("session",session)));
  }
  @GetMapping("/contracts/guest/file")
  public ResponseEntity<byte[]> file(@RequestHeader("X-Contract-Session") String session) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PDF).body(service.guestFile(session));
  }
  @PostMapping("/contracts/guest/sign")
  public void guestSign(@RequestHeader("X-Contract-Session") String session,@RequestHeader("Idempotency-Key") String key,@RequestBody Version input) throws IOException {
    service.guestSign(session,input.expectedVersion(),key);
  }
}
