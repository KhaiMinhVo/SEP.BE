package com.influencermatch.backend.campaign.repository;

import com.influencermatch.backend.campaign.controller.*;
import com.influencermatch.backend.campaign.dto.*;
import com.influencermatch.backend.campaign.enums.*;
import com.influencermatch.backend.campaign.model.*;
import com.influencermatch.backend.campaign.service.*;
import java.util.*;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CampaignContextRepository extends JpaRepository<CampaignContext, UUID> {
  Optional<CampaignContext> findFirstByCampaignIdOrderByContextVersionDesc(UUID campaignId);

  @org.springframework.data.jpa.repository.Query(value = """
      SELECT DISTINCT ON (campaign_id) * FROM campaign_context
      WHERE campaign_id IN (:ids) ORDER BY campaign_id, context_version DESC
      """, nativeQuery = true)
  List<CampaignContext> findLatestForCampaigns(
      @org.springframework.data.repository.query.Param("ids") Collection<UUID> ids);

  List<CampaignContext> findByCampaignIdOrderByContextVersionDesc(UUID campaignId);
}
