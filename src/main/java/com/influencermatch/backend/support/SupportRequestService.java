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

  public record AdminReplyEmailCommand(String subject, String message) {}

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

  @Transactional
  public SupportRequest adminReplyEmail(UUID id, AdminReplyEmailCommand cmd) {
    SupportRequest req =
        repository.findById(id).orElseThrow(() -> new NotFoundException("Support request not found"));
    String recipient = req.getRequesterEmail();
    if (recipient == null || recipient.isBlank()) {
      throw new ValidationException("Requester email is not available for this support request");
    }
    String bodyText = sanitizeText(cmd != null ? cmd.message() : null, "Message", 4000);
    if (mailSender == null) {
      throw new ValidationException("SMTP mail sender is not configured");
    }
    String rawSubject =
        cmd != null && cmd.subject() != null && !cmd.subject().isBlank()
            ? cmd.subject().trim()
            : "[InfluencerMatch Support] Phản hồi: " + req.getSubject();
    String safeSubject = rawSubject.replaceAll("[\\r\\n]+", " ");
    if (safeSubject.length() > 240) {
      safeSubject = safeSubject.substring(0, 240);
    }

    try {
      MimeMessage mime = mailSender.createMimeMessage();
      MimeMessageHelper helper = new MimeMessageHelper(mime, false, "UTF-8");
      helper.setFrom(mailFrom != null && !mailFrom.isBlank() ? mailFrom : "no-reply@influencermatch.site");
      helper.setReplyTo(SUPPORT_RECIPIENT);
      helper.setTo(recipient.trim());
      helper.setSubject(safeSubject);

      StringBuilder html = new StringBuilder();
      html.append("<div style=\"font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Arial,sans-serif;background:#f5f3ff;padding:24px 16px;color:#1e293b;\">");
      html.append("<div style=\"max-width:600px;margin:0 auto;background:#ffffff;border-radius:12px;overflow:hidden;border:1px solid #e2e8f0;box-shadow:0 4px 12px rgba(15,23,42,0.06);\">");
      html.append("<div style=\"background:linear-gradient(135deg,#5b21b6,#7c3aed);padding:20px 24px;color:#ffffff;\">");
      html.append("<div style=\"font-size:12px;opacity:0.85;letter-spacing:0.4px;text-transform:uppercase;\">InfluencerMatch Support</div>");
      html.append("<h2 style=\"margin:6px 0 0;font-size:18px;font-weight:600;\">")
          .append(HtmlUtils.htmlEscape(req.getSubject()))
          .append("</h2></div>");
      html.append("<div style=\"padding:20px 24px;\">");
      html.append("<div style=\"font-size:12px;color:#64748b;margin-bottom:12px;\">Mã yêu cầu: <strong>#")
          .append(HtmlUtils.htmlEscape(req.getId().toString().substring(0, 8)))
          .append("</strong></div>");
      html.append("<div style=\"padding:14px 16px;background:#f8fafc;border-left:3px solid #7c3aed;border-radius:6px;font-size:14px;line-height:1.6;color:#0f172a;\">")
          .append(HtmlUtils.htmlEscape(bodyText).replace("\n", "<br/>"))
          .append("</div>");
      html.append("</div>");
      html.append("<div style=\"padding:12px 24px;background:#f8fafc;border-top:1px solid #e2e8f0;font-size:12px;color:#64748b;\">")
          .append("Bạn có thể trả lời trực tiếp email này để liên hệ lại với đội ngũ hỗ trợ InfluencerMatch (")
          .append(SUPPORT_RECIPIENT)
          .append(").")
          .append("</div></div></div>");

      helper.setText(html.toString(), true);
      mailSender.send(mime);
    } catch (Exception e) {
      log.warn("Failed to send admin reply email for support request {}", id, e);
      throw new ValidationException("Không thể gửi email phản hồi: " + (e.getMessage() != null ? e.getMessage() : "SMTP error"));
    }

    Instant now = Instant.now(clock);
    if (req.getAdminResponse() == null || req.getAdminResponse().isBlank()) {
      req.setAdminResponse(bodyText);
    }
    req.setUpdatedAt(now);
    return repository.save(req);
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
      html.append("<div style=\"font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Arial,sans-serif;background:#f5f3ff;padding:24px 16px;color:#1e293b;\">");
      html.append("<div style=\"max-width:600px;margin:0 auto;background:#ffffff;border-radius:12px;overflow:hidden;border:1px solid #e2e8f0;box-shadow:0 4px 12px rgba(15,23,42,0.06);\">");
      html.append("<div style=\"background:linear-gradient(135deg,#5b21b6,#7c3aed);padding:20px 24px;color:#ffffff;\">");
      html.append("<div style=\"font-size:12px;opacity:0.85;letter-spacing:0.4px;text-transform:uppercase;\">InfluencerMatch Support</div>");
      html.append("<h2 style=\"margin:6px 0 0;font-size:18px;font-weight:600;\">")
          .append(HtmlUtils.htmlEscape(req.getSubject()))
          .append("</h2>");
      html.append("</div>");
      html.append("<div style=\"padding:20px 24px;\">");
      html.append("<table style=\"width:100%;border-collapse:collapse;font-size:14px;\">");
      html.append("<tr><td style=\"padding:8px 0;color:#64748b;width:130px;\">Mã yêu cầu</td><td style=\"padding:8px 0;font-weight:600;\">#")
          .append(HtmlUtils.htmlEscape(req.getId().toString().substring(0, 8))).append("</td></tr>");
      html.append("<tr><td style=\"padding:8px 0;color:#64748b;\">Người gửi</td><td style=\"padding:8px 0;\">")
          .append(HtmlUtils.htmlEscape(req.getRequesterEmail() != null ? req.getRequesterEmail() : req.getRequesterId().toString()))
          .append(" <span style=\"background:#ede9fe;color:#5b21b6;padding:2px 8px;border-radius:999px;font-size:12px;font-weight:600;\">")
          .append(HtmlUtils.htmlEscape(req.getRequesterRole())).append("</span></td></tr>");
      html.append("<tr><td style=\"padding:8px 0;color:#64748b;\">Danh mục</td><td style=\"padding:8px 0;font-weight:500;\">")
          .append(HtmlUtils.htmlEscape(req.getCategory())).append("</td></tr>");
      if (req.getCampaignId() != null) {
        html.append("<tr><td style=\"padding:8px 0;color:#64748b;\">Chiến dịch</td><td style=\"padding:8px 0;font-family:monospace;font-size:13px;\">")
            .append(HtmlUtils.htmlEscape(req.getCampaignId().toString())).append("</td></tr>");
      }
      if (req.getEntityType() != null || req.getEntityId() != null) {
        html.append("<tr><td style=\"padding:8px 0;color:#64748b;\">Đối tượng</td><td style=\"padding:8px 0;font-size:13px;\">")
            .append(HtmlUtils.htmlEscape(String.valueOf(req.getEntityType()))).append(" / ")
            .append(HtmlUtils.htmlEscape(String.valueOf(req.getEntityId()))).append("</td></tr>");
      }
      html.append("<tr><td style=\"padding:8px 0;color:#64748b;\">Thời gian gửi</td><td style=\"padding:8px 0;font-size:13px;\">")
          .append(HtmlUtils.htmlEscape(req.getCreatedAt().toString())).append("</td></tr>");
      html.append("</table>");
      html.append("<div style=\"margin-top:16px;padding:14px 16px;background:#f8fafc;border-left:3px solid #7c3aed;border-radius:6px;\">");
      html.append("<div style=\"font-size:12px;color:#64748b;margin-bottom:6px;font-weight:600;\">Nội dung chi tiết</div>");
      html.append("<div style=\"font-size:14px;line-height:1.55;color:#0f172a;\">")
          .append(HtmlUtils.htmlEscape(req.getDescription()).replace("\n", "<br/>"))
          .append("</div></div>");
      html.append("</div>");
      html.append("<div style=\"padding:12px 24px;background:#f8fafc;border-top:1px solid #e2e8f0;font-size:12px;color:#64748b;\">")
          .append("Email được gửi tự động từ hệ thống InfluencerMatch.")
          .append("</div></div></div>");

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
