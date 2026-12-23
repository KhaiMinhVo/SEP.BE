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
  public record Signing(boolean brand, boolean creator, boolean ready, String state, boolean released,
                        boolean brandOtpPending, boolean creatorOtpPending) {
    public Signing(boolean brand, boolean creator, boolean ready, String state, boolean released) {
      this(brand,creator,ready,state,released,false,false);
    }
  }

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
    return signingStatus(collaboration);
  }

  public Optional<Signing> signingStatus(UUID collaboration) {
    return contracts.detail(collaboration).map(s ->
        new Signing(s.brandSigned(),s.creatorSigned(),s.finalReady(),s.state(),s.released(),
            s.otpRequired() && "SIGNING".equals(s.state()) && s.brandSigned() && !s.brandOtpVerified(),
            s.otpRequired() && "SIGNING".equals(s.state()) && s.brandOtpVerified() && s.creatorSigned() && !s.creatorOtpVerified()));
  }

  public boolean pending(UUID campaign, UUID collaboration) {
    dealFor(campaign, collaboration);
    return deals.commitmentRows(campaign).stream().anyMatch(r ->
        collaboration.equals(r.get("id")) && Boolean.TRUE.equals(r.get("awaiting_signature")));
  }

  public java.time.LocalDate campaignEnd(UUID campaign) {
    return store.db.queryForObject("""
        select c.end_date from campaign c join brand_profile b on b.id=c.brand_profile_id
        where c.id=? and b.user_id=?
        """,java.time.LocalDate.class,campaign,deals.actor());
  }

  public record Candidate(UUID id, List<String> names, List<String> handles, BigDecimal fee,
      String stage, java.time.Instant deadline, boolean pendingSignature, int quantity, String kpiType, BigDecimal target, Map<String,BigDecimal> targets) {
    public Candidate(UUID id,List<String> names,List<String> handles,BigDecimal fee,String stage,
        java.time.Instant deadline,boolean pendingSignature) {
      this(id,names,handles,fee,stage,deadline,pendingSignature,0,null,null,Map.of());
    }
    public String label() { return String.join(", ", handles.stream().map(h->"@"+h).toList()); }
    public boolean committed() { return stage.startsWith("SIGN") || stage.equals("DELIVERY") || stage.equals("CONTRACT"); }
  }

  // One row per deal. Only published proposals participate, even with a later private draft.
  public List<Candidate> candidates(UUID campaign,boolean contracts) {
    var pending=new HashSet<UUID>();
    for (var row:deals.commitmentRows(campaign))
      if (Boolean.TRUE.equals(row.get("awaiting_signature"))) pending.add((UUID)row.get("id"));
    return store.db.query("""
        select d.id, p.deliverables, p.kpi_type, p.kpi_target,p.kpis, members.names, members.handles, coalesce(c.agreed_fee,p.fee) fee, c.id collaboration,
          case when c.id is not null then
            case when exists(select 1 from collaboration_contract cc where cc.collaboration_id=c.id
                 and cc.final_key is not null and cc.status in ('SIGNED','EXTERNAL_UPLOADED','TERMINATED_RECORDED')) then 'DELIVERY'
                 when a.state='SIGNING' and a.provider_data->>'creatorSigned'='true' then 'CONTRACT'
                 when a.state='SIGNING' and a.released then 'SIGN_CREATOR'
                 when a.state='SIGNING' and a.provider_data->>'brandSigned'='true' then 'CONTRACT'
                 when a.state='SIGNING' then 'SIGN_BRAND' else 'CONTRACT' end
            when p.kind='COUNTEROFFER' then 'COUNTER'
            when d.accepted_revision=p.revision then 'ACCEPTED' else 'WAIT' end stage,
          case when c.id is not null then (select min(cd.due_at) from collaboration_deliverable cd
              where cd.collaboration_id=c.id and cd.status in ('PENDING','CHANGES_REQUESTED'))
            when i.status='PENDING' and d.accepted_revision is distinct from p.revision then i.expires_at end deadline
        from cooperation_deal d join campaign ca on ca.id=d.campaign_id
        join brand_profile b on b.id=ca.brand_profile_id and b.user_id=d.brand_user_id
        join lateral (select array_agg(distinct cr.display_name) filter(where cr.display_name is not null) names,
              array_agg(distinct cr.user_name order by cr.user_name) handles
              from cooperation_member m join creator cr on cr.id=m.creator_id where m.deal_id=d.id) members on true
        join lateral (select p.* from cooperation_proposal p where p.deal_id=d.id and
          (p.kind='COUNTEROFFER' or exists(select 1 from cooperation_invitation i where i.deal_id=d.id
             and i.kind='COLLABORATION_OFFER' and i.proposal_revision=p.revision)
           or exists(select 1 from cooperation_history h where h.deal_id=d.id and
              ((h.action in ('INVITATION_CREATED','PROPOSAL_ACCEPTED') and h.revision=p.revision)
               or (h.action='DEAL_CONFIRMED' and h.metadata->>'proposalRevision'=p.revision::text))))
          order by p.revision desc limit 1) p on true
        left join lateral (select * from cooperation_invitation i where i.deal_id=d.id
          and i.proposal_revision=p.revision and i.kind='COLLABORATION_OFFER'
          order by i.created_at desc,i.id desc limit 1) i on true
        left join collaboration c on c.id=d.collaboration_id and c.campaign_id=d.campaign_id
        left join cooperation_econtract e on e.collaboration_id=c.id
        left join cooperation_econtract_attempt a on a.id=e.current_attempt
        where d.campaign_id=? and d.brand_user_id=? and members.handles is not null
          and ca.status not in ('CLOSED','ARCHIVED','COMPLETED')
          and ((d.status in ('CONTACTED','NEGOTIATING') and d.collaboration_id is null
            and (p.kind='COUNTEROFFER' or (i.expiration_reason is null and
              (i.status is null or i.status='ACCEPTED' or (i.status='PENDING' and i.expires_at>?)))))
          or (? and d.status='CONFIRMED' and c.status not in ('COMPLETED','CANCELLED','TERMINATED')))
        order by d.id
        """,(rs,n)->{
          var date=rs.getTimestamp("deadline");
          var names=rs.getArray("names");
          int quantity=0;
          for (var item:store.decode(rs.getObject("deliverables"))) quantity+=item.path("quantity").asInt();
          return new Candidate(rs.getObject("id",UUID.class),names==null?List.of():Arrays.asList((String[])names.getArray()),
              Arrays.asList((String[])rs.getArray("handles").getArray()),rs.getBigDecimal("fee"),rs.getString("stage"),
              date==null?null:date.toInstant(),rs.getObject("collaboration")!=null && pending.contains(rs.getObject("collaboration")),
              quantity,rs.getString("kpi_type"),rs.getBigDecimal("kpi_target"), rs.getString("kpis")==null ? Map.of() : KpiMetrics.targets(Map.of("kpis",rs.getString("kpis"))));
        },campaign,deals.actor(),store.time(),contracts);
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