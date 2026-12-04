package com.influencermatch.backend.user.model;

import com.influencermatch.backend.common.BaseEntity;
import com.influencermatch.backend.user.controller.*;
import com.influencermatch.backend.user.enums.*;
import com.influencermatch.backend.user.repository.*;
import com.influencermatch.backend.user.service.*;
import jakarta.persistence.AttributeOverride;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.Collection;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@SuperBuilder
@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "\"user\"")
@AttributeOverride(name = "id", column = @Column(updatable = false, nullable = false))
public class User extends BaseEntity implements UserDetails {

  @Column(nullable = false, unique = true, length = 255)
  private String email;

  /** BCrypt-hashed password. Never store or log the raw value. */
  @Column private String passwordHash;

  @Column(nullable = false, length = 150)
  private String fullName;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private Role role;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 10)
  private UserStatus status;

  @Column(nullable = false)
  private long authVersion;

  @lombok.Builder.Default
  @Column(nullable = false) private boolean emailVerified = true;

  @Column private LocalDateTime lastLoginAt;

  @com.fasterxml.jackson.annotation.JsonIgnore
  @lombok.ToString.Exclude
  @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
  @Column(name = "contract_profile", columnDefinition = "jsonb")
  private java.util.Map<String,String> contractProfile;

  @Override
  public String getPassword() {
    return passwordHash;
  }

  @Override
  public Collection<? extends GrantedAuthority> getAuthorities() {
    return com.influencermatch.backend.security.permission.RolePermissions.authorities(role);
  }

  @Override
  public String getUsername() {
    return email;
  }

  @Override
  public boolean isEnabled() {
    return !UserStatus.DISABLED.equals(status);
  }

  @Override
  public boolean isAccountNonExpired() {
    return true;
  }

  @Override
  public boolean isAccountNonLocked() {
    return !UserStatus.LOCKED.equals(status);
  }

  @Override
  public boolean isCredentialsNonExpired() {
    return true;
  }
}
