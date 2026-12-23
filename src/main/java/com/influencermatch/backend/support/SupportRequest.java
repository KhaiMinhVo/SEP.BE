package com.influencermatch.backend.support;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "support_request")
@Getter
@Setter
@NoArgsConstructor
public class SupportRequest {

  @Id
  private UUID id;

  @Column(name = "requester_id", nullable = false)
  private UUID requesterId;

  @Column(name = "requester_role", nullable = false, length = 32)
  private String requesterRole;

  @Column(name = "requester_email", length = 255)
  private String requesterEmail;

  @Column(name = "category", nullable = false, length = 64)
  private String category;

  @Column(name = "subject", nullable = false, length = 200)
  private String subject;

  @Column(name = "description", nullable = false, columnDefinition = "TEXT")
  private String description;

  @Column(name = "campaign_id")
  private UUID campaignId;

  @Column(name = "entity_type", length = 64)
  private String entityType;

  @Column(name = "entity_id", length = 128)
  private String entityId;

  @Column(name = "status", nullable = false, length = 32)
  private String status = "PENDING";

  @Column(name = "email_delivery_status", nullable = false, length = 32)
  private String emailDeliveryStatus = "PENDING";

  @Column(name = "email_error", length = 500)
  private String emailError;

  @Column(name = "admin_notification_status", nullable = false, length = 32)
  private String adminNotificationStatus = "PENDING";

  @Column(name = "admin_response", columnDefinition = "TEXT")
  private String adminResponse;

  @Column(name = "idempotency_key", length = 128)
  private String idempotencyKey;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "resolved_at")
  private Instant resolvedAt;
}
