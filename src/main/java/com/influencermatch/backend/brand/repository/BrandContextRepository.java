package com.influencermatch.backend.brand.repository;

import com.influencermatch.backend.brand.controller.*;
import com.influencermatch.backend.brand.dto.*;
import com.influencermatch.backend.brand.enums.*;
import com.influencermatch.backend.brand.model.*;
import com.influencermatch.backend.brand.service.*;
import java.util.*;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BrandContextRepository extends JpaRepository<BrandContext, UUID> {
  @org.springframework.data.jpa.repository.Query(value = """
      SELECT DISTINCT ON (brand_profile_id) * FROM brand_context
      WHERE brand_profile_id IN (:ids) ORDER BY brand_profile_id, context_version DESC
      """, nativeQuery = true)
  List<BrandContext> findLatestForProfiles(
      @org.springframework.data.repository.query.Param("ids") Collection<UUID> ids);

  Optional<BrandContext> findFirstByBrandProfileIdOrderByContextVersionDesc(UUID brandProfileId);

  default Optional<BrandContext> findByBrandProfileId(UUID brandProfileId) {
    return findFirstByBrandProfileIdOrderByContextVersionDesc(brandProfileId);
  }
}
