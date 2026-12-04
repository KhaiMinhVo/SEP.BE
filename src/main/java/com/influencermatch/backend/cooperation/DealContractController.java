package com.influencermatch.backend.cooperation;

import com.influencermatch.backend.common.dto.ApiResponse;
import com.influencermatch.backend.exception.ValidationException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.io.IOException;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequiredArgsConstructor
public class DealContractController {
  private static final String BRAND = "/campaigns/{campaign}/deals/{deal}/contract";
  private static final String CREATOR = "/creators/portal/cooperation-deals/{deal}/contract";
  private final DealService deals;

  public record Draft(@Min(1) long revision, @NotNull @Size(max=10000) String extraTerms, UUID previousDraftId) {}
  public record Decision(@Min(1) long revision, @NotNull UUID documentId) {}

  @GetMapping(BRAND)
  public ApiResponse<?> brand(@PathVariable UUID campaign, @PathVariable UUID deal) {
    return ApiResponse.ok(deals.contractStatus(campaign, deal));
  }

  @GetMapping(CREATOR)
  public ApiResponse<?> creator(@PathVariable UUID deal) {
    return ApiResponse.ok(deals.contractStatus(null, deal));
  }

  @GetMapping("/collaborations/{collaboration}/hand-signature-deal")
  public ApiResponse<?> legacy(@PathVariable UUID collaboration) {
    return ApiResponse.ok(deals.legacyContractDeal(collaboration));
  }

  @PostMapping(value=BRAND + "/draft", consumes=MediaType.APPLICATION_JSON_VALUE)
  public ApiResponse<?> draft(@PathVariable UUID campaign, @PathVariable UUID deal, @Valid @RequestBody Draft draft) throws IOException {
    return ApiResponse.ok(deals.prepareContract(campaign, deal, draft.revision(), draft.previousDraftId(), draft.extraTerms(), null, false));
  }

  @PostMapping(value=BRAND + "/draft", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
  public ApiResponse<?> replace(@PathVariable UUID campaign, @PathVariable UUID deal,
      @RequestParam long revision, @RequestParam UUID previousDraftId, @RequestPart MultipartFile file) throws IOException {
    String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase(Locale.ROOT);
    if (!name.endsWith(".docx") && !name.endsWith(".pdf")) throw new ValidationException("Chọn tệp Word .docx hoặc PDF.");
    return ApiResponse.ok(deals.prepareContract(campaign, deal, revision, previousDraftId, "", bytes(file), name.endsWith(".docx")));
  }

  @PostMapping(value=BRAND + "/signed", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
  public ApiResponse<?> brandSigned(@PathVariable UUID campaign, @PathVariable UUID deal,
      @RequestParam long revision, @RequestParam UUID documentId, @RequestPart MultipartFile file) throws IOException {
    return ApiResponse.ok(deals.uploadSignedContract(campaign, deal, revision, documentId, signedPdf(file)));
  }

  @PostMapping(value=CREATOR + "/signed", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
  public ApiResponse<?> creatorSigned(@PathVariable UUID deal,
      @RequestParam long revision, @RequestParam UUID documentId, @RequestPart MultipartFile file) throws IOException {
    return ApiResponse.ok(deals.uploadSignedContract(null, deal, revision, documentId, signedPdf(file)));
  }

  @PostMapping(BRAND + "/send-legacy")
  public ApiResponse<?> sendLegacy(@PathVariable UUID campaign, @PathVariable UUID deal, @Valid @RequestBody Decision body) {
    return ApiResponse.ok(deals.sendLegacyContract(campaign, deal, body.revision(), body.documentId()));
  }

  @PostMapping(CREATOR + "/confirm")
  public ApiResponse<?> confirm(@PathVariable UUID deal, @Valid @RequestBody Decision body,
      @RequestHeader("Idempotency-Key") String key) {
    return ApiResponse.ok(deals.confirmSignedContract(deal, body, key));
  }

  @GetMapping(BRAND + "/files/{file}")
  public ResponseEntity<byte[]> brandFile(@PathVariable UUID campaign, @PathVariable UUID deal, @PathVariable UUID file,
      @RequestParam(defaultValue="false") boolean word) {
    return response(deals.contractFile(campaign, deal, file, word));
  }

  @GetMapping(CREATOR + "/files/{file}")
  public ResponseEntity<byte[]> creatorFile(@PathVariable UUID deal, @PathVariable UUID file) {
    return response(deals.contractFile(null, deal, file, false));
  }

  private ResponseEntity<byte[]> response(DealContractDocuments.DocumentFile file) {
    String extension = file.word() ? "docx" : "pdf";
    return ResponseEntity.ok().cacheControl(CacheControl.noStore())
        .header("X-Content-Type-Options", "nosniff")
        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=hop-dong." + extension)
        .contentType(file.word() ? MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
            : MediaType.APPLICATION_PDF)
        .body(file.bytes());
  }

  private byte[] signedPdf(MultipartFile file) throws IOException {
    String name = file.getOriginalFilename();
    if (name == null || !name.toLowerCase(Locale.ROOT).endsWith(".pdf"))
      throw new ValidationException("Chọn bản scan PDF đã ký.");
    return bytes(file);
  }

  private byte[] bytes(MultipartFile file) throws IOException {
    if (file.isEmpty() || file.getSize() > 15L * 1024 * 1024) throw new ValidationException("Tệp phải có nội dung và tối đa 15 MiB.");
    return file.getBytes();
  }
}
