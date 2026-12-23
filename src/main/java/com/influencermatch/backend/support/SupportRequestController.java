package com.influencermatch.backend.support;

import com.influencermatch.backend.user.model.User;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping
@RequiredArgsConstructor
public class SupportRequestController {

  private final SupportRequestService supportRequestService;

  @PostMapping("/support/requests")
  @PreAuthorize("isAuthenticated()")
  public SupportRequest submit(
      @AuthenticationPrincipal User actor,
      @RequestBody SupportRequestService.SubmitCommand command) {
    return supportRequestService.submit(actor, command);
  }

  @GetMapping("/support/requests/my")
  @PreAuthorize("isAuthenticated()")
  public List<SupportRequest> myRequests(@AuthenticationPrincipal User actor) {
    return supportRequestService.listMine(actor);
  }

  @GetMapping("/admin/support/requests")
  @PreAuthorize("hasRole('ADMIN')")
  public List<SupportRequest> adminList(
      @RequestParam(required = false) String status,
      @RequestParam(required = false) String category) {
    return supportRequestService.listAllForAdmin(status, category);
  }

  @PatchMapping("/admin/support/requests/{id}")
  @PreAuthorize("hasRole('ADMIN')")
  public SupportRequest adminUpdate(
      @PathVariable UUID id,
      @RequestBody SupportRequestService.AdminUpdateCommand command) {
    return supportRequestService.adminUpdate(id, command);
  }

  @PostMapping("/admin/support/requests/{id}/reply-email")
  @PreAuthorize("hasRole('ADMIN')")
  public SupportRequest adminReplyEmail(
      @PathVariable UUID id,
      @RequestBody SupportRequestService.AdminReplyEmailCommand command) {
    return supportRequestService.adminReplyEmail(id, command);
  }
}
