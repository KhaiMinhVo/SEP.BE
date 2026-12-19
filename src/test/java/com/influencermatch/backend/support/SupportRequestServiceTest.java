package com.influencermatch.backend.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.influencermatch.backend.exception.ForbiddenException;
import com.influencermatch.backend.notification.service.NotificationService;
import com.influencermatch.backend.user.enums.Role;
import com.influencermatch.backend.user.model.User;
import com.influencermatch.backend.user.repository.UserRepository;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;

class SupportRequestServiceTest {

  private static final Instant FIXED_NOW = Instant.parse("2026-12-19T12:00:00Z");
  private final Clock clock = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

  private SupportRequestRepository repository;
  private NotificationService notificationService;
  private UserRepository userRepository;
  private JavaMailSender mailSender;
  private SupportRequestService service;

  @BeforeEach
  void setUp() {
    repository = mock(SupportRequestRepository.class);
    notificationService = mock(NotificationService.class);
    userRepository = mock(UserRepository.class);
    mailSender = mock(JavaMailSender.class);
    service = new SupportRequestService(repository, notificationService, userRepository, clock);
    ReflectionTestUtils.setField(service, "mailSender", mailSender);
    ReflectionTestUtils.setField(service, "mailFrom", "no-reply@influencermatch.site");
    when(repository.save(any(SupportRequest.class))).thenAnswer(inv -> inv.getArgument(0));
  }

  private User actor(Role role) {
    User u = new User();
    u.setId(UUID.randomUUID());
    u.setRole(role);
    u.setEmail(role.name().toLowerCase() + "@example.com");
    return u;
  }

  @Test
  void submitPersistsSendsEmailToConfiguredRecipientAndNotifiesAdmin() throws Exception {
    User brand = actor(Role.BRAND);
    User admin = actor(Role.ADMIN);
    when(userRepository.findAll()).thenReturn(List.of(admin));
    MimeMessage mime = new MimeMessage(Session.getDefaultInstance(new Properties()));
    when(mailSender.createMimeMessage()).thenReturn(mime);

    SupportRequest saved =
        service.submit(
            brand,
            new SupportRequestService.SubmitCommand(
                "CAMPAIGN_RECOMMENDATION",
                "Cannot see recommendation run",
                "Please help check run status.",
                UUID.randomUUID(),
                null,
                null,
                "idem-1"));

    assertThat(saved.getStatus()).isEqualTo("PENDING");
    assertThat(saved.getEmailDeliveryStatus()).isEqualTo("SENT");
    assertThat(saved.getAdminNotificationStatus()).isEqualTo("SENT");
    assertThat(mime.getAllRecipients()[0].toString()).isEqualTo(SupportRequestService.SUPPORT_RECIPIENT);
    assertThat(mime.getSubject()).isEqualTo("[InfluencerMatch Support] " + saved.getId() + " — CAMPAIGN_RECOMMENDATION");
    verify(notificationService, times(1))
        .createAndDispatch(eq(admin.getId()), eq("SUPPORT_REQUEST_CREATED"), any(), any(), eq("/admin/support"), eq(saved.getId()), eq(false));
  }

  @Test
  void emailFailureDoesNotDeletePersistedRequestAndIdempotencyPreventsDuplicate() {
    User creator = actor(Role.CREATOR);
    User admin = actor(Role.ADMIN);
    when(userRepository.findAll()).thenReturn(List.of(admin));
    MimeMessage mime = new MimeMessage(Session.getDefaultInstance(new Properties()));
    when(mailSender.createMimeMessage()).thenReturn(mime);
    doThrow(new MailSendException("SMTP down")).when(mailSender).send(any(MimeMessage.class));

    SupportRequest saved =
        service.submit(
            creator,
            new SupportRequestService.SubmitCommand(
                "PAYMENT",
                "Payment confirmation issue",
                "Bank transfer confirmed but status pending.",
                null,
                null,
                null,
                "idem-2"));

    assertThat(saved.getEmailDeliveryStatus()).isEqualTo("FAILED");
    assertThat(saved.getAdminNotificationStatus()).isEqualTo("SENT");

    when(repository.findByRequesterIdAndIdempotencyKey(creator.getId(), "idem-2"))
        .thenReturn(Optional.of(saved));
    SupportRequest duplicate =
        service.submit(
            creator,
            new SupportRequestService.SubmitCommand(
                "PAYMENT", "Payment confirmation issue", "Retry", null, null, null, "idem-2"));
    assertThat(duplicate.getId()).isEqualTo(saved.getId());
  }

  @Test
  void adminResolveNotifiesRequesterAndUnauthenticatedIsRejected() {
    User brand = actor(Role.BRAND);
    SupportRequest req = new SupportRequest();
    req.setId(UUID.randomUUID());
    req.setRequesterId(brand.getId());
    req.setSubject("Need help");
    req.setStatus("PENDING");
    when(repository.findById(req.getId())).thenReturn(Optional.of(req));

    SupportRequest updated =
        service.adminUpdate(req.getId(), new SupportRequestService.AdminUpdateCommand("RESOLVED", "Fixed."));
    assertThat(updated.getStatus()).isEqualTo("RESOLVED");
    assertThat(updated.getResolvedAt()).isEqualTo(FIXED_NOW);
    verify(notificationService)
        .createAndDispatch(eq(brand.getId()), eq("SUPPORT_REQUEST_RESOLVED"), any(), any(), eq("/dashboard"), eq(req.getId()), eq(false));

    assertThatThrownBy(() -> service.submit(null, new SupportRequestService.SubmitCommand("OTHER", "a", "b", null, null, null, null)))
        .isInstanceOf(ForbiddenException.class);
  }
}
