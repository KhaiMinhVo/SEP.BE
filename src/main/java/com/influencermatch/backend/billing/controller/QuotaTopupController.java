package com.influencermatch.backend.billing.controller;

import com.influencermatch.backend.billing.dto.PaymentResponse;
import com.influencermatch.backend.billing.service.QuotaTopupService;
import com.influencermatch.backend.common.dto.ApiResponse;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController @RequiredArgsConstructor
public class QuotaTopupController {
  private final QuotaTopupService service;

  @GetMapping("/billing/topups")
  @PreAuthorize("hasAuthority('MANAGE_OWN_SUBSCRIPTION')")
  public ApiResponse<List<QuotaTopupService.Offer>> catalog() {
    return ApiResponse.ok(service.catalog(false));
  }

  @PostMapping("/billing/topups/{kind}/payos")
  @PreAuthorize("hasAuthority('MANAGE_OWN_SUBSCRIPTION')")
  public ApiResponse<PaymentResponse> checkout(@PathVariable String kind) {
    return ApiResponse.ok(service.checkout(kind));
  }

  @GetMapping("/admin/billing/topups")
  @PreAuthorize("hasAuthority('MANAGE_PLAN')")
  public ApiResponse<List<QuotaTopupService.Offer>> adminCatalog() {
    return ApiResponse.ok(service.catalog(true));
  }

  @PutMapping("/admin/billing/topups/{kind}")
  @PreAuthorize("hasAuthority('MANAGE_PLAN')")
  public ApiResponse<QuotaTopupService.Offer> configure(
      @PathVariable String kind, @RequestBody QuotaTopupService.OfferUpdate update) {
    return ApiResponse.ok(service.configure(kind, update));
  }
}
