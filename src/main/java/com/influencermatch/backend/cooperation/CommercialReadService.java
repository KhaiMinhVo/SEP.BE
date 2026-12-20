package com.influencermatch.backend.cooperation;

import java.util.*;
import java.math.BigDecimal;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Narrow projections for CRM. Never refresh the provider or mutate invitation state here. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CommercialReadService {
  private final DealStore store;
  private final DealService deals;
  private final EContractWorkflow contracts;

  public record Offer(UUID id, String creator, BigDecimal fee) {}
  public record Signing(boolean brand, boolean creator, boolean ready, String state, boolean released) {}

  public UUID dealFor(UUID campaign, UUID collaboration) {
    var row = store.one("""
        select d.id from cooperation_deal d join collaboration c on c.id=d.collaboration_id
        where d.campaign_id=? and c.campaign_id=d.campaign_id and c.id=? and d.brand_user_id=?
        """,campaign,collaboration,deals.actor());
    UUID id = (UUID) row.get("id");
    deals.readOwned(campaign,id);
    return id;
  }

  public Optional<Signing> signing(UUID campaign, UUID collaboration) {
    dealFor(campaign, collaboration);
    return contracts.detail(collaboration).map(s ->
        new Signing(s.brandSigned(),s.creatorSigned(),s.finalReady(),s.state(),s.released()));
  }

  public boolean pending(UUID campaign, UUID collaboration) {
    dealFor(campaign, collaboration);
    return deals.commitmentRows(campaign).stream().anyMatch(r ->
        collaboration.equals(r.get("id")) && Boolean.TRUE.equals(r.get("awaiting_signature")));
  }

  // Mirror contractFinalized, without the fee threshold, so both outcomes can be shown.
  public List<Offer> activeOffers(UUID campaign) {
    return store.db.query("""
        select d.id,p.fee, string_agg(distinct c.user_name, ', ' order by c.user_name) as creator
        from cooperation_deal d join cooperation_proposal p on p.deal_id=d.id
        join cooperation_member m on m.deal_id=d.id join creator c on c.id=m.creator_id
        where d.campaign_id=? and d.brand_user_id=? and d.status in ('CONTACTED','NEGOTIATING')
          and p.kind='OFFER' and p.revision=(select max(revision) from cooperation_proposal where deal_id=d.id)
          and exists (select 1 from cooperation_invitation i where i.deal_id=d.id
            and i.proposal_revision=p.revision and i.status='PENDING' and i.expires_at>?)
        group by d.id,p.fee order by d.id
        """,(rs,n) -> new Offer(rs.getObject("id",UUID.class),rs.getString("creator"),rs.getBigDecimal("fee")),
        campaign,deals.actor(),store.time());
  }
}