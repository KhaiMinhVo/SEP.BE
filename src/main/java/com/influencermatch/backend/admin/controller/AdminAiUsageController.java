package com.influencermatch.backend.admin.controller;

import com.influencermatch.backend.admin.service.AiUsageService;
import com.influencermatch.backend.common.dto.ApiResponse;
import java.time.LocalDate;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/admin/ai-usage")
@RequiredArgsConstructor
public class AdminAiUsageController {
  private final AiUsageService service;

  @GetMapping
  @PreAuthorize("hasRole('ADMIN')")
  public ApiResponse<Map<String, Object>> summary(
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
    LocalDate end = to == null ? LocalDate.now() : to;
    LocalDate start = from == null ? end.minusDays(29) : from;
    if (start.isAfter(end) || start.isBefore(end.minusYears(1))) throw new IllegalArgumentException("Invalid date range");
    return ApiResponse.ok(service.summary(start, end));
  }
}
