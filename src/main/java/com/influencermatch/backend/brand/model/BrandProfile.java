package com.influencermatch.backend.brand.model;

import com.influencermatch.backend.brand.controller.*;
import com.influencermatch.backend.brand.dto.*;
import com.influencermatch.backend.brand.enums.*;
import com.influencermatch.backend.brand.repository.*;
import com.influencermatch.backend.brand.service.*;
import com.influencermatch.backend.common.BaseEntity;
import com.influencermatch.backend.user.model.User;
import jakarta.persistence.*;
import java.util.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "brand_profile")
@AttributeOverride(name = "id", column = @Column(updatable = false, nullable = false))
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@SuperBuilder
public class BrandProfile extends BaseEntity {

  @Column(length = 2048) private String logoUrl;
  @Column(length = 500) private String logoStorageKey;
  @Column(length = 100) private String logoMimeType;
  @Column private Long logoSizeBytes;
  @Column private java.time.LocalDateTime logoUpdatedAt;
  @Column(length = 2048) private String coverImageUrl;
  @Column(length = 500) private String coverImageStorageKey;
  @Column(length = 100) private String coverImageMimeType;
  @Column private Long coverImageSizeBytes;
  @Column private java.time.LocalDateTime coverImageUpdatedAt;

  @OneToOne(fetch = FetchType.LAZY)
  @JoinColumn(unique = true)
  private User user;

  public boolean isOwnedBy(UUID userId) {
    return user != null && user.getId().equals(userId);
  }

  @Column(nullable = false, length = 200)
  private String businessName;

  private String phoneNumber;
  private long profileRevision;

  @Column(length = 1000)
  private String positioning;

  @Column(length = 4000)
  private String guidelines;

  @Builder.Default private String onboardingStatus = "PENDING";
  private java.time.Instant onboardingCompletedAt;

  @Column(length = 120)
  private String industry;

  @Builder.Default
  @JdbcTypeCode(SqlTypes.ARRAY)
  @Column(columnDefinition = "text[]", nullable = false)
  private List<String> productCategories = new ArrayList<>();

  @Column(length = 500)
  private String website;

  @Column(length = 150)
  private String location;

  @Builder.Default
  @JdbcTypeCode(SqlTypes.ARRAY)
  @Column(columnDefinition = "text[]", nullable = false)
  private List<String> targetMarkets = new ArrayList<>();

  @Builder.Default
  @JdbcTypeCode(SqlTypes.ARRAY)
  @Column(columnDefinition = "text[]", nullable = false)
  private List<String> targetAudiences = new ArrayList<>();

  @Column(length = 150)
  private String brandTone;

  @Builder.Default
  @JdbcTypeCode(SqlTypes.ARRAY)
  @Column(columnDefinition = "text[]", nullable = false)
  private List<String> preferredPlatforms = new ArrayList<>();

  @Column(length = 1000)
  private String description;
}
