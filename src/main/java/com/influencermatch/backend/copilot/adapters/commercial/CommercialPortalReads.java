package com.influencermatch.backend.copilot.adapters.commercial;

import com.influencermatch.backend.cooperation.KpiMetrics;

import com.influencermatch.backend.cooperation.*;
import com.influencermatch.backend.creator.portal.CreatorPortalProjection;
import com.influencermatch.backend.creator.portal.PortalDtos.RateCardItem;
import com.influencermatch.backend.exception.ForbiddenException;
import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
class CommercialPortalReads {
  private final JdbcTemplate db;
  private final CreatorPortalProjection portal;
  private final CommercialReadService contracts;
  private final DealService deals;

  record Claim(String status, String reason, boolean linked, boolean invitation) {}
  record Due(UUID collaboration, String campaign, Instant at, int count, boolean proposed) {}

  Claim claim(UUID user, UUID claim) {
    return db.query("""
        select cc.status, case when cc.status='REJECTED' then cc.reason
          when cc.status='REVOKED' then cc.revoke_reason end reason,
          cc.cooperation_invitation_id is not null bound, c.id, m.user_id
        from creator_claim cc join creator c on c.id=cc.creator_id
        left join creator_master m on m.id=c.master_id
        where cc.claimant_id=? and cc.id=?
        """,(r,n)->new Claim(r.getString("status"),r.getString("reason"),
          user.equals(r.getObject("user_id")) && verified(r.getObject("id",UUID.class)),r.getBoolean("bound")),
          user,claim).stream().findFirst().orElseThrow(CommercialPortalReads::denied);
  }

  static ForbiddenException denied() { return new ForbiddenException("Commercial context unavailable"); }

  boolean verified(UUID channel) {
    var view=portal.project(List.of(channel),false).get(channel);
    return view!=null && view.verification()!=null && view.verification().verified();
  }

  record OAuth(String platform,String state,String match,String failure) {}

  Optional<OAuth> oauth(UUID user,long version,UUID session) {
    return db.query("""
        select platform,case when status in ('NEW','READY','EXCHANGING') and expires_at<=now()
          then 'EXPIRED' else status end state, match_status, failure_code
        from (
          select platform,status,expires_at,null::text match_status,null::text failure_code
          from meta_oauth_session where id=? and user_id=? and auth_version=?
          union all
          select 'TIKTOK',status,expires_at,match_status,failure_code
          from tiktok_oauth_session where id=? and user_id=? and auth_version=?
        ) own_session
        """,(r,n)->new OAuth(r.getString(1),r.getString(2),r.getString(3),r.getString(4)),
        session,user,version,session,user,version).stream().findFirst();
  }

  List<UUID> channels(UUID user) {
    return db.queryForList("""
        select c.id from creator c join creator_master m on m.id=c.master_id
        where m.user_id=? and c.source_type='AUTHORIZED' order by c.id
        """,UUID.class,user);
  }

  List<RateCardItem> cards(UUID channel) {
    return portal.rateCards(channel);
  }

  Map<String,Object> collaboration(UUID user, UUID id) {
    UUID deal=db.queryForList("""
        select d.id from cooperation_deal d join creator_master m on m.id=d.master_id
        where d.collaboration_id=? and m.user_id=?
        """,UUID.class,id,user).stream().findFirst().orElseThrow(CommercialPortalReads::denied);
    return CommercialReport.map(deals.portalGet(deal));
  }

  Map<String,Object> progress(UUID user, UUID id) {
    if (!deals.canAccessCollaboration(user,id)) throw denied();
    var row = db.queryForMap("""
        select c.committed_kpis,c.committed_kpi_type,c.committed_kpi_target,
        (select calculation from collaboration_outcome_revision where collaboration_id=c.id
          order by revision desc limit 1) metrics
        from collaboration c where c.id=?
        """,id);
    return KpiMetrics.results(row, KpiMetrics.calculation(row.get("metrics")));
  }

  Optional<CommercialReadService.Signing> signing(UUID id) {
    return contracts.signingStatus(id);
  }

  List<Due> schedule(UUID user) {
    var allowed=new HashMap<UUID,Boolean>();
    var rows=db.query("""
        select c.id, ca.name, cd.due_at, count(*) total
        from collaboration_deliverable cd join collaboration c on c.id=cd.collaboration_id
        join campaign ca on ca.id=c.campaign_id
        join creator ch on ch.id=cd.creator_id join creator_master m on m.id=ch.master_id
        where m.user_id=? and ch.source_type='AUTHORIZED'
          and c.status not in ('COMPLETED','CANCELLED','TERMINATED')
          and cd.status in ('PENDING','CHANGES_REQUESTED')
        group by c.id,ca.name,cd.due_at order by cd.due_at
        """,(r,n)->new Due(r.getObject("id",UUID.class),r.getString("name"),
            r.getTimestamp("due_at").toInstant(),r.getInt("total"),false),user);
    return rows.stream().filter(d->allowed.computeIfAbsent(d.collaboration(),id->{
      if(!deals.canAccessCollaboration(user,id)) return false;
      try {
        deals.requireCreatorContractReady(id);
        return true;
      } catch (ForbiddenException unavailable) {
        return false;
      }
    })).toList();
  }

  Map<UUID,Instant> deadlines(UUID user) {
    Map<UUID,Instant> result=new HashMap<>();
    db.query("""
        select i.deal_id,max(i.expires_at) deadline from cooperation_invitation i
        join cooperation_deal d on d.id=i.deal_id join creator_master m on m.id=d.master_id
        where m.user_id=? and i.status='PENDING' and i.expires_at is not null
        group by i.deal_id
        """,r->{result.put(r.getObject("deal_id",UUID.class),r.getTimestamp("deadline").toInstant());},user);
    return result;
  }
}
