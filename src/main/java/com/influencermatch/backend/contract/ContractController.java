package com.influencermatch.backend.contract;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import com.influencermatch.backend.common.dto.ApiResponse;

@RestController
@RequestMapping("/collaborations/{collaboration}/contracts")
@RequiredArgsConstructor
public class ContractController {
  private final ContractService service;
  private final ContractWrites writes;
  public record Draft(@NotNull @Size(max=10000) String extraTerms) {}

  @GetMapping
  public ApiResponse<?> current(@PathVariable UUID collaboration) {
    return ApiResponse.ok(service.detail(collaboration).orElse(null));
  }

  @PostMapping
  public ApiResponse<?> draft(@PathVariable UUID collaboration,@RequestHeader("Idempotency-Key") String key,@Valid @RequestBody Draft request) throws IOException {
    return ApiResponse.ok(writes.run("draft:"+collaboration,key,request,()->service.draft(collaboration,request.extraTerms())));
  }

  @GetMapping(value="/{id}/file", produces=MediaType.APPLICATION_PDF_VALUE)
  public ResponseEntity<byte[]> file(@PathVariable UUID collaboration,@PathVariable UUID id) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PDF)
        .body(service.file(collaboration,id));
  }
  public record Edit(long expectedVersion,@NotNull @Size(max=10000) String extraTerms) {}
  @PutMapping("/{id}")
  public ApiResponse<?> edit(@PathVariable UUID collaboration,@PathVariable UUID id,@RequestHeader("Idempotency-Key") String key,@Valid @RequestBody Edit input) throws IOException {
    return ApiResponse.ok(writes.run("edit:"+collaboration+":"+id,key,input,()->service.edit(collaboration,id,input.expectedVersion(),input.extraTerms())));
  }
  public record Decision(long expectedVersion,@jakarta.validation.constraints.NotBlank @Size(max=2000) String reason) {}

  @PostMapping("/{id}/revoke")
  public void revoke(@PathVariable UUID collaboration,@PathVariable UUID id,@RequestHeader("Idempotency-Key") String key,@Valid @RequestBody Decision body) throws IOException {
    writes.run("revoke:"+collaboration+":"+id,key,body,()->{service.close(collaboration,id,body.expectedVersion(),body.reason(),false); return true;});
  }
  @PostMapping("/{id}/termination")
  public void terminate(@PathVariable UUID collaboration,@PathVariable UUID id,@RequestHeader("Idempotency-Key") String key,@Valid @RequestBody Decision body) throws IOException {
    writes.run("terminate:"+collaboration+":"+id,key,body,()->{service.close(collaboration,id,body.expectedVersion(),body.reason(),true); return true;});
  }
  @PostMapping(value="/{id}/external-upload",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
  public ApiResponse<?> external(@PathVariable UUID collaboration,@PathVariable UUID id,@RequestParam long expectedVersion,
      @RequestHeader("Idempotency-Key") String key,@RequestPart org.springframework.web.multipart.MultipartFile file) throws IOException {
    if (file.getSize()>15L*1024*1024) throw new com.influencermatch.backend.exception.ValidationException("PDF exceeds 15 MiB");
    byte[] pdf=file.getBytes();
    return ApiResponse.ok(writes.run("external:"+collaboration+":"+id,key,java.util.List.of(expectedVersion,ContractStorageService.hash(pdf)),()->service.external(collaboration,id,expectedVersion,pdf)));
  }
  @PostMapping(value="/acceptance-certificate",produces=MediaType.APPLICATION_PDF_VALUE)
  public ResponseEntity<byte[]> certificate(@PathVariable UUID collaboration) throws IOException {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PDF)
        .body(service.certificate(collaboration));
  }
}