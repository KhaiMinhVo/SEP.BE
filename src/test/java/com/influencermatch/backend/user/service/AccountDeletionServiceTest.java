package com.influencermatch.backend.user.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.influencermatch.backend.audit.service.AuditService;
import com.influencermatch.backend.exception.*;
import com.influencermatch.backend.security.permission.Permission;
import com.influencermatch.backend.user.dto.DeleteUserRequest;
import com.influencermatch.backend.user.enums.*;
import com.influencermatch.backend.user.model.User;
import com.influencermatch.backend.user.repository.UserRepository;
import jakarta.validation.Validation;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class AccountDeletionServiceTest {
  private final UserRepository users = mock(UserRepository.class);
  private final AdminAccessGuard guard = mock(AdminAccessGuard.class);
  private final JdbcTemplate db = mock(JdbcTemplate.class);
  private final AuditService audit = mock(AuditService.class);
  private final User actor = User.builder().id(UUID.randomUUID()).role(Role.ADMIN).status(UserStatus.ACTIVE).build();

  @BeforeEach
  void authenticate() {
    SecurityContextHolder.getContext().setAuthentication(
        new UsernamePasswordAuthenticationToken(actor, null, actor.getAuthorities()));
  }

  @AfterEach
  void clear() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void refusesLastActiveAdminBeforeAnyDataCleanup() {
    var target = User.builder().id(UUID.randomUUID()).role(Role.ADMIN).status(UserStatus.ACTIVE)
        .email("admin@example.test").build();
    when(guard.lock(target.getId(), Permission.DELETE_USER)).thenReturn(target);
    when(users.countByRoleAndStatus(Role.ADMIN, UserStatus.ACTIVE)).thenReturn(1L);
    try (var validators = Validation.buildDefaultValidatorFactory()) {
      var service = new AccountDeletionService(users, guard, db, audit, validators.getValidator());
      assertThatThrownBy(() -> service.delete(target.getId(), new DeleteUserRequest(target.getEmail(), "Reset")))
          .isInstanceOf(BusinessException.class).hasMessageContaining("At least one active administrator");
    }
    verifyNoInteractions(db, audit);
    verify(users, never()).delete(any(User.class));
  }

  @Test
  void normalizesConfirmationAndRejectsBlankOrOversizedReasons() {
    var request = new DeleteUserRequest("  USER@EXAMPLE.TEST  ", "  Reset account  ");
    assertThat(request.email()).isEqualTo("user@example.test");
    assertThat(request.reason()).isEqualTo("Reset account");
    try (var validators = Validation.buildDefaultValidatorFactory()) {
      var validator = validators.getValidator();
      assertThat(validator.validate(request)).isEmpty();
      for (String reason : new String[] {" ", "x".repeat(501)})
        assertThat(validator.validate(new DeleteUserRequest(request.email(), reason))).isNotEmpty();
      var service = new AccountDeletionService(users, guard, db, audit, validator);
      assertThatThrownBy(() -> service.delete(UUID.randomUUID(), null)).isInstanceOf(ValidationException.class);
    }
    verifyNoInteractions(guard, db, audit);
  }
}
