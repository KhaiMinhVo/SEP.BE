package com.influencermatch.backend.copilot.context;

import com.influencermatch.backend.security.permission.Permission;
import com.influencermatch.backend.security.permission.Permissions;
import com.influencermatch.backend.user.enums.Role;
import com.influencermatch.backend.user.model.User;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

public record AuthenticatedActor(
    UUID userId,
    Role role,
    long authVersion,
    Set<String> authorities) {

  public static AuthenticatedActor fromSecurityContext() {
    User user = Permissions.actor();
    var auth = SecurityContextHolder.getContext().getAuthentication();
    Set<String> authorities = auth == null
        ? Set.of()
        : auth.getAuthorities().stream()
            .map(GrantedAuthority::getAuthority)
            .collect(Collectors.toUnmodifiableSet());
    return new AuthenticatedActor(user.getId(), user.getRole(), user.getAuthVersion(), authorities);
  }

  public boolean hasPermission(Permission permission) {
    return authorities.contains(permission.name());
  }

  public boolean isBrand() {
    return role == Role.BRAND;
  }

  public boolean isCreator() {
    return role == Role.CREATOR;
  }

  public boolean isAdminOrManager() {
    return role == Role.ADMIN || role == Role.DATA_MANAGER;
  }
}
