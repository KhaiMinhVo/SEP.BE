package com.influencermatch.backend.exception;

import org.springframework.http.HttpStatus;

public enum ErrorCode {
  CHANNEL_PLATFORM_ALREADY_LINKED(HttpStatus.CONFLICT, "A channel is already linked for this platform"),
  CHANNEL_UNLINK_BLOCKED(HttpStatus.CONFLICT, "This channel has a live invitation or collaboration"),
  CREATOR_PROFILE_REVISION_CONFLICT(HttpStatus.CONFLICT, "Creator profile revision changed"),
  DEAL_DRAFT_NOT_ALLOWED(HttpStatus.CONFLICT, "Đề xuất đã được gửi trước đó. Bạn có thể chỉnh sửa và gửi đề xuất mới để tiếp tục thương lượng."),
  DEAL_OWNERSHIP_CHANGED(HttpStatus.CONFLICT, "Channel ownership changed"),
  DEAL_REVISION_CONFLICT(HttpStatus.CONFLICT, "Deal revision changed"),
  DEAL_STATE_CONFLICT(HttpStatus.CONFLICT, "Deal workflow conflict"),
  COLLABORATION_VIDEO_REQUIRED(HttpStatus.CONFLICT, "Video submission required"),
  ECONTRACT_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "eContract unavailable"),
  COLLABORATION_VIDEO_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Video storage unavailable"),
  DEAL_BUDGET_EXCEEDED(HttpStatus.CONFLICT, "Campaign budget exceeded"),
  DEAL_BUDGET_UNAVAILABLE(HttpStatus.CONFLICT, "Campaign commitment cannot be assessed"),
  INVITATION_BUDGET_EXPIRED(HttpStatus.CONFLICT, "Lời mời hết hạn do ngân sách chiến dịch không còn đủ."),
  DEAL_SINGLE_LIMIT(HttpStatus.CONFLICT, "Single Creator limit reached"),
  IDEMPOTENCY_CONFLICT(HttpStatus.CONFLICT, "Idempotency key already used for different content"),
  POLICY_VERSION_CHANGED(HttpStatus.CONFLICT, "Policy version changed"),
  GOOGLE_LOGIN_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Google Login unavailable"),
  GOOGLE_ACCOUNT_LINK_REQUIRED(HttpStatus.CONFLICT, "Existing account requires explicit linking"),
  GOOGLE_LOGIN_REPLAY(HttpStatus.CONFLICT, "Google login session already used"),
  META_OAUTH_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Meta OAuth unavailable"),
  INSTAGRAM_OAUTH_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Instagram Login unavailable"),
  META_OAUTH_INVALID_STATE(HttpStatus.BAD_REQUEST, "Invalid Meta OAuth state"),
  META_OAUTH_SESSION_EXPIRED(HttpStatus.CONFLICT, "Meta OAuth session expired"),
  META_OAUTH_ALREADY_PROCESSED(HttpStatus.CONFLICT, "Meta OAuth request already processed"),
  META_AUTHORIZATION_REJECTED(HttpStatus.FORBIDDEN, "Meta authorization rejected"),
  META_PROVIDER_ERROR(HttpStatus.BAD_GATEWAY, "Meta verification unavailable"),
  META_ACCOUNT_NOT_MATCHED(HttpStatus.CONFLICT, "Meta account does not match an existing channel"),
  CLAIM_EMAIL_NOT_RETRYABLE(HttpStatus.CONFLICT, "Claim email cannot be retried"),
  CLAIM_EMAIL_RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "Claim email retry limit exceeded"),
  CREATOR_INVITATION_PENDING(HttpStatus.CONFLICT, "A pending invitation already exists"),
  SOCIAL_PROOF_UNAVAILABLE(
      HttpStatus.SERVICE_UNAVAILABLE, "Social provider verification unavailable"),
  EMAIL_NOT_VERIFIED(HttpStatus.FORBIDDEN, "Email is not verified"),
  EMAIL_ALREADY_VERIFIED(HttpStatus.CONFLICT, "Email is already verified"),
  EMAIL_OTP_INVALID_OR_EXPIRED(HttpStatus.BAD_REQUEST, "OTP is invalid or expired"),
  EMAIL_OTP_RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "Email verification limit exceeded"),
  EMAIL_DELIVERY_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Email delivery unavailable"),
  CREATOR_INVITATION_INVALID(
      HttpStatus.BAD_REQUEST, "Invitation is invalid, expired or already used"),
  DATA_QUALITY_REVIEW_CONFLICT(HttpStatus.CONFLICT, "Snapshot is no longer pending quality review"),
  CREATOR_IDENTITY_CONFLICT(HttpStatus.CONFLICT, "Channel username conflicts with a stored external ID"),
  CREATOR_CLAIM_CONFLICT(HttpStatus.CONFLICT, "Creator claim conflict"),
  CREATOR_ALREADY_LINKED(
      HttpStatus.CONFLICT, "Creator account has already been claimed and linked"),
  IDENTITY_MISMATCH(
      HttpStatus.CONFLICT, "Authenticated identity does not match target creator account"),
  INVITATION_ALREADY_PROCESSED(HttpStatus.CONFLICT, "Invitation has already been processed"),
  INVITATION_EXPIRED(HttpStatus.CONFLICT, "Invitation has expired"),
  CREATOR_ROLE_CHANGE_CONFLICT(
      HttpStatus.CONFLICT, "Creator has active ownership or pending claims"),
  COLLABORATION_ALREADY_EXISTS(HttpStatus.CONFLICT, "Collaboration already exists"),
  OUTCOME_ALREADY_EXISTS(HttpStatus.CONFLICT, "Outcome already exists"),
  CREATOR_REVIEW_ALREADY_EXISTS(HttpStatus.CONFLICT, "Creator review already exists"),
  INVALID_COLLABORATION_STATE(HttpStatus.CONFLICT, "Collaboration workflow conflict"),
  LAST_ACTIVE_ADMIN(HttpStatus.CONFLICT, "The last active administrator cannot be removed"),
  BRAND_ROLE_CHANGE_CONFLICT(
      HttpStatus.CONFLICT, "Brand profile prevents internal role assignment"),
  INGESTION_NOT_CONFIGURED(HttpStatus.SERVICE_UNAVAILABLE, "Creator ingestion is not configured"),
  PAID_PLAN_REQUIRES_PAYMENT(HttpStatus.CONFLICT, "Paid subscription requires checkout"),
  SUBSCRIPTION_CONFLICT(HttpStatus.CONFLICT, "An active subscription already exists"),
  VALIDATION_ERROR(HttpStatus.BAD_REQUEST, "Validation failed"),
  MALFORMED_REQUEST(HttpStatus.BAD_REQUEST, "Malformed request"),
  EMAIL_ALREADY_EXISTS(HttpStatus.CONFLICT, "Email already exists"),
  UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "Authentication required"),
  ACCOUNT_DISABLED(HttpStatus.UNAUTHORIZED, "Account disabled"),
  ACCOUNT_LOCKED(HttpStatus.UNAUTHORIZED, "Account locked"),
  ACCESS_DENIED(HttpStatus.FORBIDDEN, "Access denied"),
  RESOURCE_NOT_FOUND(HttpStatus.NOT_FOUND, "Resource not found"),
  RESOURCE_ALREADY_EXISTS(HttpStatus.CONFLICT, "Resource already exists"),
  BRAND_NOT_FOUND(HttpStatus.NOT_FOUND, "Brand not found"),
  PRECONDITION_REQUIRED(
      org.springframework.http.HttpStatus.PRECONDITION_REQUIRED, "If-Match is required"),
  CAMPAIGN_REVISION_CONFLICT(
      org.springframework.http.HttpStatus.CONFLICT, "Campaign revision changed"),
  CAMPAIGN_EMBEDDING_NOT_READY(
      org.springframework.http.HttpStatus.CONFLICT, "Campaign embedding is not ready"),
  CAMPAIGN_EMBEDDING_RETRY_CONFLICT(
      org.springframework.http.HttpStatus.CONFLICT, "Campaign embedding cannot be retried"),
  RECOMMENDATION_NO_CANDIDATES(
      org.springframework.http.HttpStatus.CONFLICT, "No eligible recommendation candidates"),
  BRAND_REVISION_CONFLICT(
      org.springframework.http.HttpStatus.CONFLICT, "Brand profile revision changed"),
  BRAND_EMBEDDING_RETRY_CONFLICT(
      org.springframework.http.HttpStatus.CONFLICT,
      "Embedding cannot be retried in its current state"),
  BRAND_ALREADY_EXISTS(HttpStatus.CONFLICT, "Brand already exists"),
  CAMPAIGN_NOT_FOUND(HttpStatus.NOT_FOUND, "Campaign not found"),
  CAMPAIGN_NOT_EDITABLE(HttpStatus.CONFLICT, "Campaign is not editable"),
  INVALID_CAMPAIGN_TRANSITION(HttpStatus.CONFLICT, "Invalid campaign status transition"),
  CAMPAIGN_CONTEXT_NOT_READY(HttpStatus.CONFLICT, "Campaign context is not ready"),
  INVALID_CAMPAIGN_RANGE(HttpStatus.BAD_REQUEST, "Invalid campaign range"),
  USER_NOT_BRAND(HttpStatus.BAD_REQUEST, "User is not a brand account"),
  OPTIMISTIC_CONFLICT(HttpStatus.CONFLICT, "Concurrent update conflict"),
  QUOTA_EXCEEDED(HttpStatus.CONFLICT, "Campaign quota exceeded for current subscription plan"),
  SUBSCRIPTION_REQUIRED(HttpStatus.FORBIDDEN, "Active subscription required"),
  METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "Method not allowed"),
  UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported media type"),
  AI_SERVICE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "AI service is unavailable"),
  AI_PARSE_ERROR(HttpStatus.BAD_GATEWAY, "AI returned an unprocessable response"),
  TIKTOK_OAUTH_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "TikTok OAuth unavailable"),
  TIKTOK_INVALID_STATE(HttpStatus.BAD_REQUEST, "Invalid TikTok state"),
  TIKTOK_SESSION_EXPIRED(HttpStatus.BAD_REQUEST, "TikTok session expired"),
  TIKTOK_ALREADY_PROCESSED(HttpStatus.CONFLICT, "TikTok session already processed"),
  TIKTOK_AUTHORIZATION_REJECTED(HttpStatus.FORBIDDEN, "TikTok authorization rejected"),
  TIKTOK_PROVIDER_ERROR(HttpStatus.BAD_GATEWAY, "TikTok provider error"),
  TIKTOK_IDENTITY_RESOLUTION_FAILED(HttpStatus.BAD_GATEWAY, "TikTok identity resolution failed"),
  CAMPAIGN_IMAGE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Campaign image storage unavailable"),
  CAMPAIGN_DELETE_BLOCKED(HttpStatus.CONFLICT, "Campaign cannot be permanently deleted"),
  RECOMMENDATION_REQUIRED(HttpStatus.CONFLICT, "Recommendation required before outreach"),
  UPLOAD_TOO_LARGE(HttpStatus.PAYLOAD_TOO_LARGE, "Upload exceeds size limit"),
  CRAWLER_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Crawler is unavailable"),
  COPILOT_RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "Copilot rate limit exceeded"),
  ACCOUNT_DELETE_BLOCKED(HttpStatus.CONFLICT, "Account deletion blocked by linked data"),
  INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "Internal server error");
  private final HttpStatus status;
  private final String title;

  ErrorCode(HttpStatus status, String title) {
    this.status = status;
    this.title = title;
  }

  public HttpStatus status() {
    return status;
  }

  public String title() {
    return title;
  }
}
