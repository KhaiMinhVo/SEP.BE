package com.influencermatch.backend.security;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.influencermatch.backend.audit.service.AuditService;
import com.influencermatch.backend.exception.*;
import com.influencermatch.backend.security.permission.*;
import com.influencermatch.backend.security.permission.model.*;
import com.influencermatch.backend.security.permission.repository.*;
import com.influencermatch.backend.security.permission.service.RolePermissionService;
import static com.influencermatch.backend.security.permission.dto.RolePermissionDtos.*;
import com.influencermatch.backend.user.enums.*;
import com.influencermatch.backend.user.model.User;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class RolePermissionServiceTest {
  final RolePermissionConfigRepository configs=mock(RolePermissionConfigRepository.class);
  final RolePermissionOverrideRepository overrides=mock(RolePermissionOverrideRepository.class);
  final AuditService audit=mock(AuditService.class);
  final ValidatorFactory factory=Validation.buildDefaultValidatorFactory();
  final RolePermissionService service=new RolePermissionService(configs,overrides,audit,factory.getValidator(),mock(com.influencermatch.backend.user.service.AdminAccessGuard.class));
  @BeforeEach void admin() {
    var user=User.builder().role(Role.ADMIN).status(UserStatus.ACTIVE).build();
    SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user,null,user.getAuthorities()));
  }
  @AfterEach void cleanup() { factory.close(); SecurityContextHolder.clearContext(); }
  RolePermissionConfig config() {
    var config=new RolePermissionConfig();config.setId(UUID.randomUUID());config.setRole(Role.BRAND);
    when(configs.lockByRole(Role.BRAND)).thenReturn(Optional.of(config));return config;
  }
  Update update(long version, Permission p, boolean enabled) { return new Update(version,List.of(new Change(p,enabled))); }
  @Test
  @DisplayName("updateRolePermissions UTCID01 [N]: Changed permission is saved, versioned and audited")
  void disabledCapabilityIsPersistedAndAudited() {
    var config=config();
    var result=service.update(Role.BRAND,update(0,Permission.CREATE_CAMPAIGN,false));
    assertThat(result.version()).isEqualTo(1);
    assertThat(result.permissions()).filteredOn(p -> p.permission()==Permission.CREATE_CAMPAIGN)
        .singleElement().satisfies(p -> {
          assertThat(p.enabled()).isFalse();
          assertThat(p.defaultEnabled()).isTrue();
          assertThat(p.editable()).isTrue();
        });
    verify(overrides).save(any());
    verify(audit).record(eq("UPDATE_ROLE_PERMISSIONS"),eq("ROLE_PERMISSION"),eq(config.getId()),any(),any(),anyString());
  }
  @Test
  @DisplayName("updateRolePermissions UTCID02 [N]: Matching permission state is a no-op")
  void enablingDefaultIsNoop() {
    config();service.update(Role.BRAND,update(0,Permission.CREATE_CAMPAIGN,true));
    verifyNoInteractions(audit);verify(overrides,never()).save(any());verify(configs,never()).save(any());
  }

  @Test
  @DisplayName("updateRolePermissions UTCID03 [B]: One supported change updates one override and increments version once")
  void enablingPreviouslyDisabledPermissionUpdatesExistingRowAndVersionOnce() {
    var config = config();
    var row = new RolePermissionOverride();
    row.setId(UUID.randomUUID()); row.setRole(Role.BRAND);
    row.setPermission(Permission.CREATE_CAMPAIGN); row.setEnabled(false);
    when(overrides.findByRole(Role.BRAND)).thenReturn(List.of(row));
    var result = service.update(Role.BRAND, update(0, Permission.CREATE_CAMPAIGN, true));
    assertThat(row.isEnabled()).isTrue();
    assertThat(result.version()).isEqualTo(1);
    assertThat(result.permissions()).filteredOn(p -> p.permission() == Permission.CREATE_CAMPAIGN)
        .singleElement().satisfies(p -> assertThat(p.enabled()).isTrue());
    verify(overrides).save(row);
    verify(configs).save(config);
    verify(overrides).flush(); verify(configs).flush();
    verify(audit).record(eq("UPDATE_ROLE_PERMISSIONS"), eq("ROLE_PERMISSION"), eq(config.getId()),
        any(), eq(result), anyString());
  }
  @Test
  @DisplayName("updateRolePermissions UTCID04 [A]: Stale version rejects changes without saving")
  void staleVersionDoesNotWrite() {
    config();
    assertThatThrownBy(() -> service.update(Role.BRAND,update(1,Permission.CREATE_CAMPAIGN,false)))
        .isInstanceOfSatisfying(BusinessException.class,e -> assertThat(e.code()).isEqualTo(ErrorCode.OPTIMISTIC_CONFLICT));
    verifyNoInteractions(overrides,audit);
  }
  @Test void nonAdminCannotCallServiceDirectly() {
    var user=User.builder().role(Role.BRAND).status(UserStatus.ACTIVE).build();
    SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user,null,user.getAuthorities()));
    assertThatThrownBy(service::catalog).isInstanceOf(ForbiddenException.class);
    assertThatThrownBy(() -> service.update(Role.BRAND,update(0,Permission.CREATE_CAMPAIGN,false))).isInstanceOf(ForbiddenException.class);
    verifyNoInteractions(configs,overrides,audit);
  }
  @Test
  @org.junit.jupiter.api.DisplayName("updateRolePermissions UTCID05 [A]: Duplicate permission in changes throws ValidationException")
  void updateRolePermissions_duplicatePermissionThrowsValidation() {
    var request = new Update(0L, List.of(
        new Change(Permission.CREATE_CAMPAIGN, true),
        new Change(Permission.CREATE_CAMPAIGN, false)));
    assertThatThrownBy(() -> service.update(Role.BRAND, request))
        .isInstanceOf(BusinessException.class);
    verifyNoInteractions(configs, overrides, audit);
  }

  @Test
  @org.junit.jupiter.api.DisplayName("updateRolePermissions UTCID06 [A]: ADMIN role is rejected with ValidationException")
  void updateRolePermissions_adminRoleThrowsValidation() {
    assertThatThrownBy(() -> service.update(Role.ADMIN, update(0, Permission.VIEW_USER, false)))
        .isInstanceOf(BusinessException.class);
    verifyNoInteractions(configs, overrides, audit);
  }

  @Test
  @DisplayName("updateRolePermissions UTCID07 [A]: Permission outside the target role is rejected without saving")
  void updateRolePermissions_outOfRolePermissionDoesNotWrite() {
    assertThat(RolePermissions.forRole(Role.BRAND)).doesNotContain(Permission.VIEW_USER);
    var request = update(0, Permission.VIEW_USER, false);

    assertThatThrownBy(() -> service.update(Role.BRAND, request))
        .isInstanceOfSatisfying(BusinessException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION_ERROR));

    verifyNoInteractions(configs, overrides, audit);
  }
}
