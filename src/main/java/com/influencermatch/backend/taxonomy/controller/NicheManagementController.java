package com.influencermatch.backend.taxonomy.controller;

import com.influencermatch.backend.common.dto.ApiResponse;
import com.influencermatch.backend.taxonomy.dto.NicheRequest;
import com.influencermatch.backend.taxonomy.model.Niche;
import com.influencermatch.backend.taxonomy.service.NicheService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping({"/data/crawl-fields", "/data/niches"})
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('DATA_MANAGER', 'ADMIN')")
@Tag(name = "Quản lý ngành hàng")
public class NicheManagementController {
  private final NicheService service;
  private final com.influencermatch.backend.taxonomy.service.NicheKeywordSuggestionService suggestions;

  @PostMapping("/suggest-keywords")
  @Operation(summary = "AI gợi ý từ khóa từ tên và mô tả ngành hàng; không lưu danh mục")
  public ApiResponse<java.util.Map<String, List<String>>> suggestKeywords(
      @Valid @RequestBody com.influencermatch.backend.taxonomy.dto.KeywordSuggestionRequest request) {
    return ApiResponse.ok(java.util.Map.of("keywords", suggestions.suggest(request)));
  }

  @GetMapping
  public ApiResponse<List<Niche>> list() { return ApiResponse.ok(service.list()); }

  @GetMapping("/stats")
  @Operation(summary = "Phân bổ số lượng Creator theo từng ngành hàng (DM-06 Stats)")
  public ApiResponse<List<java.util.Map<String, Object>>> stats() {
    return ApiResponse.ok(service.getStats());
  }

  @PostMapping
  public ApiResponse<Niche> create(@Valid @RequestBody NicheRequest request) {
    return ApiResponse.ok(service.create(request));
  }

  @PutMapping("/{id}")
  public ApiResponse<Niche> update(@PathVariable UUID id, @Valid @RequestBody NicheRequest request) {
    return ApiResponse.ok(service.update(id, request));
  }

  @DeleteMapping("/{id}")
  public ApiResponse<Void> delete(@PathVariable UUID id) {
    service.delete(id);
    return ApiResponse.empty();
  }
}
