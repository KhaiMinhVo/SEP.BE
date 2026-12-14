package com.influencermatch.backend.collaboration.repository;

import com.influencermatch.backend.collaboration.model.CreatorReview;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CreatorReviewRepository extends JpaRepository<CreatorReview, UUID> {
  boolean existsByCollaborationId(UUID collaborationId);
  Optional<CreatorReview> findByCollaborationId(UUID collaborationId);

  @Query("select r.collaboration.id from CreatorReview r where r.collaboration.id in :ids")
  Set<UUID> findCollaborationIdsWithReview(@Param("ids") Collection<UUID> ids);
}
