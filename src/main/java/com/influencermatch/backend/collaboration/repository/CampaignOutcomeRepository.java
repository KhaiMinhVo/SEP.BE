package com.influencermatch.backend.collaboration.repository;

import com.influencermatch.backend.collaboration.model.CampaignOutcome;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CampaignOutcomeRepository extends JpaRepository<CampaignOutcome, UUID> {
  Optional<CampaignOutcome> findByCollaborationId(UUID collaborationId);

  boolean existsByCollaborationId(UUID collaborationId);

  @Query("select o.collaboration.id from CampaignOutcome o where o.collaboration.id in :ids")
  Set<UUID> findCollaborationIdsWithOutcome(@Param("ids") Collection<UUID> ids);
}
