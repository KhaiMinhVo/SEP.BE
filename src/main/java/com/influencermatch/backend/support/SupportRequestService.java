package com.influencermatch.backend.support;

import com.influencermatch.backend.exception.ForbiddenException;
import com.influencermatch.backend.exception.NotFoundException;
import com.influencermatch.backend.exception.ValidationException;
import com.influencermatch.backend.notification.service.NotificationService;
import com.influencermatch.backend.user.enums.Role;
import com.influencermatch.backend.user.model.User;
import com.influencermatch.backend.user.repository.UserRepository;
import jakarta.mail.internet.MimeMessage;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;

@Service
@Slf4j
public class SupportRequestService {

  public static final String SUPPORT_RECIPIENT = "influencermatch.sep491@gmail.com";

  private static final Set<String> VALID_CATEGORIES =
      Set.of(
          "CAMPAIGN_RECOMMENDATION",
          "CREATOR_DATA",
          "CRM_CONTRACT",
          "COLLAB_ACCEPTANCE",
          "PERFORMANCE",
          "ACCOUNT_SUBSCRIPTION",
          "PAYMENT",
          "TECHNICAL_ISSUE",
          "OTHER");

  private static final Set<String> VALID_STATUSES = Set.of("PENDING", "IN_REVIEW", "RESOLVED");

  private final SupportRequestRepository repository;
  private final NotificationService notificationService;
  private final UserRepository userRepository;
  private final Clock clock;

  @Autowired(required = false)
  private JavaMailSender mailSender;

  @Value("${app.mail.from:no-reply@influencermatch.site}")
  private String mailFrom;

  @Autowired
  public SupportRequestService(
      SupportRequestRepository repository,
      NotificationService notificationService,
      UserRepository userRepository,
      Clock clock) {
    this.repository = repository;
    this.notificationService = notificationService;
    this.userRepository = userRepository;
    this.clock = clock;
  }

  public record SubmitCommand(
      String category,
      String subject,
      String description,
      UUID campaignId,
      String entityType,
      String entityId,
      String idempotencyKey) {}

  public record AdminUpdateCommand(String status, String adminResponse) {}

  @Transactional
  public SupportRequest submit(User actor, SubmitCommand cmd) {
    if (actor == null || actor.getId() == null) {
      throw new ForbiddenException("Authentication required");
    }
    if (actor.getRole() != Role.BRAND && actor.getRole() != Role.CREATOR && actor.getRole() != Role.ADMIN) {
      throw new ForbiddenException("Only authenticated Brand or Creator users can submit support requests");
    }
    String category = normalizeCategory(cmd.category());
    String subject = sanitizeText(cmd.subject(), "Subject", 200);
    String description = sanitizeText(cmd.description(), "Description", 4000);
    String idemKey =
        cmd.idempotencyKey() != null && !cmd.idempotencyKey().isBlank()
            ? cmd.idempotencyKey().trim().substring(0, Math.min(128, cmd.idempotencyKey().trim().length()))
            : null;

    if (idemKey != null) {
      var existing = repository.findByRequesterIdAndIdempotencyKey(actor.getId(), idemKey);
      if (existing.isPresent()) {
        return existing.get();
      }
    }

    Instant now = Instant.now(clock);
    SupportRequest req = new SupportRequest();
    req.setId(UUID.randomUUID());
    req.setRequesterId(actor.getId());
    req.setRequesterRole(actor.getRole().name());
    req.setRequesterEmail(actor.getEmail());
    req.setCategory(category);
    req.setSubject(subject);
    req.setDescription(description);
    req.setCampaignId(cmd.campaignId());
    req.setEntityType(cmd.entityType() != null && !cmd.entityType().isBlank() ? cmd.entityType().trim() : null);
    req.setEntityId(cmd.entityId() != null && !cmd.entityId().isBlank() ? cmd.entityId().trim() : null);
    req.setStatus("PENDING");
    req.setEmailDeliveryStatus("PENDING");
    req.setAdminNotificationStatus("PENDING");
    req.setIdempotencyKey(idemKey);
    req.setCreatedAt(now);
    req.setUpdatedAt(now);

    SupportRequest saved = repository.save(req);

    deliverSupportEmail(saved);
    notifyAdmins(saved);

    return repository.save(saved);
  }

  public List<SupportRequest> listMine(User actor) {
    if (actor == null || actor.getId() == null) {
      throw new ForbiddenException("Authentication required");
    }
    return repository.findByRequesterIdOrderByCreatedAtDesc(actor.getId());
  }

  public List<SupportRequest> listAllForAdmin(String status, String category) {
    return repository.findAllByOrderByCreatedAtDesc().stream()
        .filter(r -> status == null || status.isBlank() || status.equalsIgnoreCase(r.getStatus()))
        .filter(r -> category == null || category.isBlank() || category.equalsIgnoreCase(r.getCategory()))
        .toList();
  }

  @Transactional
  public SupportRequest adminUpdate(UUID id, AdminUpdateCommand cmd) {
    SupportRequest req =
        repository.findById(id).orElseThrow(() -> new NotFoundException("Support request not found"));
    String nextStatus = cmd.status() != null ? cmd.status().trim().toUpperCase() : req.getStatus();
    if (!VALID_STATUSES.contains(nextStatus)) {
      throw new ValidationException("Invalid support request status");
    }
    String previousStatus = req.getStatus();
    req.setStatus(nextStatus);
    if (cmd.adminResponse() != null) {
      req.setAdminResponse(cmd.adminResponse().trim());
    }
    Instant now = Instant.now(clock);
    req.setUpdatedAt(now);
    if ("RESOLVED".equals(nextStatus) && req.getResolvedAt() == null) {
      req.setResolvedAt(now);
    }
    SupportRequest saved = repository.save(req);

    if ("RESOLVED".equals(nextStatus) && !"RESOLVED".equals(previousStatus)) {
      try {
        notificationService.createAndDispatch(
            saved.getRequesterId(),
            "SUPPORT_REQUEST_RESOLVED",
            "Yêu cầu hỗ trợ đã được xử lý",
            "Yêu cầu \"" + saved.getSubject() + "\" đã được cập nhật trạng thái RESOLVED.",
            "/dashboard",
            saved.getId(),
            false);
      } catch (Exception e) {
        log.warn("Failed to notify requester {} for support resolution {}", saved.getRequesterId(), saved.getId(), e);
      }
    }
    return saved;
  }

  private void deliverSupportEmail(SupportRequest req) {
    if (mailSender == null) {
      req.setEmailDeliveryStatus("UNAVAILABLE");
      req.setEmailError("SMTP_NOT_CONFIGURED");
      return;
    }
    try {
      String safeSubject =
          ("[InfluencerMatch Support] " + req.getId() + " — " + req.getCategory())
              .replaceAll("[\\r\\n]+", " ");
      MimeMessage message = mailSender.createMimeMessage();
      MimeMessageHelper helper = new MimeMessageHelper(message, false, "UTF-8");
      helper.setFrom(mailFrom != null && !mailFrom.isBlank() ? mailFrom : "no-reply@influencermatch.site");
      helper.setTo(SUPPORT_RECIPIENT);
      helper.setSubject(safeSubject);

      StringBuilder html = new StringBuilder();
      html.append("<h3>InfluencerMatch Support Request</h3>");
      html.append("<p><strong>Request ID:</strong> ").append(HtmlUtils.htmlEscape(req.getId().toString())).append("</p>");
      html.append("<p><strong>Requester:</strong> ").append(HtmlUtils.htmlEscape(req.getRequesterId().toString()))
          .append(" (").append(HtmlUtils.htmlEscape(req.getRequesterRole())).append(")</p>");
      html.append("<p><strong>Email:</strong> ")
          .append(HtmlUtils.htmlEscape(req.getRequesterEmail() != null ? req.getRequesterEmail() : "N/A"))
          .append("</p>");
      html.append("<p><strong>Category:</strong> ").append(HtmlUtils.htmlEscape(req.getCategory())).append("</p>");
      html.append("<p><strong>Subject:</strong> ").append(HtmlUtils.htmlEscape(req.getSubject())).append("</p>");
      html.append("<p><strong>Description:</strong><br/>")
          .append(HtmlUtils.htmlEscape(req.getDescription()).replace("\n", "<br/>"))
          .append("</p>");
      if (req.getCampaignId() != null) {
        html.append("<p><strong>Campaign ID:</strong> ").append(HtmlUtils.htmlEscape(req.getCampaignId().toString())).append("</p>");
      }
      if (req.getEntityType() != null || req.getEntityId() != null) {
        html.append("<p><strong>Entity:</strong> ")
            .append(HtmlUtils.htmlEscape(String.valueOf(req.getEntityType())))
            .append(" / ")
            .append(HtmlUtils.htmlEscape(String.valueOf(req.getEntityId())))
            .append("</p>");
      }
      html.append("<p><strong>Submitted At:</strong> ").append(HtmlUtils.htmlEscape(req.getCreatedAt().toString())).append("</p>");

      helper.setText(html.toString(), true);
      mailSender.send(message);
      req.setEmailDeliveryStatus("SENT");
      req.setEmailError(null);
    } catch (Exception e) {
      log.warn("Support email delivery failed for request {}", req.getId(), e);
      req.setEmailDeliveryStatus("FAILED");
      String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
      req.setEmailError(msg.substring(0, Math.min(500, msg.length())));
    }
  }

  private void notifyAdmins(SupportRequest req) {
    try {
      List<User> admins = userRepository.findAll().stream().filter(u -> u.getRole() == Role.ADMIN).toList();
      for (User admin : admins) {
        notificationService.createAndDispatch(
            admin.getId(),
            "SUPPORT_REQUEST_CREATED",
            "Yêu cầu hỗ trợ mới: " + req.getCategory(),
            "[" + req.getId().toString().substring(0, 8) + "] " + req.getSubject(),
            "/admin/support",
            req.getId(),
            false);
      }
      req.setAdminNotificationStatus("SENT");
    } catch (Exception e) {
      log.warn("Failed to notify admins for support request {}", req.getId(), e);
      req.setAdminNotificationStatus("FAILED");
    }
  }

  private static String normalizeCategory(String raw) {
    if (raw == null || raw.isBlank()) {
      throw new ValidationException("Category is required");
    }
    String upper = raw.trim().toUpperCase();
    if (!VALID_CATEGORIES.contains(upper)) {
      throw new ValidationException("Unsupported support category: " + upper);
    }
    return upper;
  }

  private static String sanitizeText(String raw, String field, int maxLen) {
    if (raw == null || raw.trim().isEmpty()) {
      throw new ValidationException(field + " is required");
    }
    String trimmed = raw.trim();
    if (trimmed.length() > maxLen) {
      throw new ValidationException(field + " exceeds maximum length of " + maxLen);
    }
    return trimmed;
  }
}
