package com.influencermatch.backend.user.dto;

import jakarta.validation.constraints.*;
import java.util.Locale;

public record DeleteUserRequest(
    @NotBlank @Email @Size(max = 255) String email,
    @NotBlank @Size(max = 500) String reason) {
  public DeleteUserRequest {
    email = email == null ? null : email.trim().toLowerCase(Locale.ROOT);
    reason = reason == null ? null : reason.trim();
  }
}
