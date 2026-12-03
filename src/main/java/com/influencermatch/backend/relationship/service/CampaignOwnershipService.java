package com.influencermatch.backend.relationship.service;

import com.influencermatch.backend.campaign.model.Campaign;
import com.influencermatch.backend.campaign.repository.CampaignRepository;
import com.influencermatch.backend.exception.NotFoundException;
import com.influencermatch.backend.security.permission.*;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service @RequiredArgsConstructor
public class CampaignOwnershipService {
  private final CampaignRepository campaigns;
  // Live discovery calls this without an outer transaction and OSIV is disabled.
  // Keep the lazy campaign -> brand -> user traversal inside the persistence session.
  @Transactional(readOnly = true)
  public Campaign requireOwned(UUID id) {
    Permissions.require(Permission.VIEW_OWN_CAMPAIGN);
    UUID actorId=Permissions.actor().getId();
    return campaigns.findById(id).filter(c->c.getBrandProfile().getUser().getId().equals(actorId))
        .orElseThrow(()->new NotFoundException("Campaign not found"));
  }
}
