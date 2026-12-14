package com.influencermatch.backend.user;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.influencermatch.backend.support.PostgresApiTestSupport;
import com.influencermatch.backend.support.TestAuthHttp;
import com.influencermatch.backend.user.enums.Role;
import com.influencermatch.backend.user.model.User;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

@org.springframework.test.context.TestPropertySource(properties =
    "application.auth.email-verification.secret=account-deletion-test-secret-at-least-32-characters")
class AccountDeletionPostgresIntegrationTest extends PostgresApiTestSupport {
  @org.springframework.boot.test.mock.mockito.MockBean
  com.influencermatch.backend.auth.service.VerificationEmailSender verificationEmailSender;

  private Map<String, String> confirmation(User user) {
    return Map.of("email", user.getEmail(), "reason", "Release email for a new registration");
  }

  private UUID brandHistory(User owner) throws Exception {
    UUID brand = createBrand(owner), campaign = UUID.randomUUID();
    jdbc.update("""
        insert into campaign(id,brand_profile_id,name,status,created_at,updated_at)
        values(?,?,'Retained campaign','DRAFT',now(),now())
        """, campaign, brand);
    UUID subscription = grantCampaignSubscription(brand, 10);
    jdbc.update("""
        insert into payment(id,brand_profile_id,subscription_id,amount,currency,payment_gateway,status,created_at)
        values(gen_random_uuid(),?,?,100000,'VND','TEST','SUCCESS',now())
        """, brand, subscription);
    UUID creator = shortlistedCreator(campaign, owner), relationship = UUID.randomUUID();
    jdbc.update("""
        insert into public_creator_metric(id,creator_id,collected_at,freshness_status,quality_reviewed_by,quality_reviewed_at)
        values(gen_random_uuid(),?,now(),'FRESH',?,now())
        """, creator, owner.getId());
    jdbc.update("""
        insert into relationship(id,user_id,creator_id,campaign_id,stage,created_at,updated_at)
        values(?,?,?,?,'CONFIRMED',now(),now())
        """, relationship, owner.getId(), creator, campaign);
    UUID collaboration = UUID.randomUUID(), deal = UUID.randomUUID(), proposal = UUID.randomUUID();
    jdbc.update("""
        insert into collaboration(id,relationship_id,campaign_id,creator_id,status,updated_at)
        values(?,?,?,?,'PLANNED',now())
        """, collaboration, relationship, campaign, creator);
    jdbc.update("insert into collaboration_channel values(?,?,?)", collaboration, creator, relationship);
    jdbc.update("""
        insert into cooperation_deal(id,campaign_id,brand_user_id,recipient_key,status,created_at,updated_at)
        values(?,?,?,?,'CONFIRMED',now(),now())
        """, deal, campaign, owner.getId(), "CHANNEL:" + creator);
    jdbc.update("""
        insert into cooperation_proposal(id,deal_id,revision,author_id,kind,fee,currency,deliverables,terms,created_at)
        values(?,?,1,?,'OFFER',100000,'VND','[]','Immutable terms',now())
        """, proposal, deal, owner.getId());
    UUID deliverable = UUID.randomUUID();
    jdbc.update("""
        insert into collaboration_deliverable(id,collaboration_id,creator_id,proposal_id,content_type,
          due_at,acceptance_checklist,max_revision_rounds,source,created_at)
        values(?,?,?,?,'Review',now(),'[]',1,'CREATOR_PORTAL',now())
        """, deliverable, collaboration, creator, proposal);
    jdbc.update("""
        insert into collaboration_submission(id,deliverable_id,revision,url,actor_id,source,created_at)
        values(gen_random_uuid(),?,1,'https://example.com/video',?,'CREATOR_PORTAL',now())
        """, deliverable, owner.getId());
    jdbc.update("""
        insert into collaboration_content_review(id,deliverable_id,submission_revision,decision,checklist,actor_id,created_at)
        values(gen_random_uuid(),?,1,'APPROVE','[]',?,now())
        """, deliverable, owner.getId());
    jdbc.update("""
        insert into collaboration_outcome_revision(id,collaboration_id,revision,payload,calculation,actor_id,reason,created_at)
        values(gen_random_uuid(),?,1,'{}','{}',?,'Retained outcome',now())
        """, collaboration, owner.getId());
    jdbc.update("""
        insert into collaboration_contract(id,collaboration_id,proposal_id,proposal_revision,locked_terms,
          draft_key,draft_sha256,status,signing_method,verification_level,final_key,final_sha256)
        values(gen_random_uuid(),?,?,1,'{}','draft',?,'SIGNED','PORTAL_OTP','OTP_CONFIRMED','final',?)
        """, collaboration, proposal, "a".repeat(64), "b".repeat(64));
    return brand;
  }

  @Test
  void removesAccountAndGoogleIdentityButRetainsLinkedBusinessHistoryAndAllowsRegistration() throws Exception {
    var admin = account(Role.ADMIN);
    var owner = account(Role.BRAND);
    var other = account(Role.BRAND);
    UUID brand = brandHistory(owner);
    var oldSession = login(owner);
    UUID identity = UUID.randomUUID();
    UUID authSession = jdbc.queryForObject("select id from auth_session where user_id=? limit 1", UUID.class, owner.getId());
    jdbc.update("""
        insert into meta_oauth_session(id,user_id,auth_version,platform,state_hash,browser_binding_hash,status,expires_at,created_at,updated_at,auth_session_id)
        values(gen_random_uuid(),?,0,'FACEBOOK',?,'browser','NEW',now()+interval '1 hour',now(),now(),?)
        """, owner.getId(), UUID.randomUUID().toString(), authSession);
    jdbc.update("""
        insert into tiktok_oauth_session(id,user_id,auth_version,client_key,state_hash,browser_binding_hash,status,expires_at,created_at,updated_at,auth_session_id)
        values(gen_random_uuid(),?,0,'client',?,'browser','NEW',now()+interval '1 hour',now(),now(),?)
        """, owner.getId(), UUID.randomUUID().toString(), authSession);
    jdbc.update("""
        insert into notification(id,user_id,type,title,message,created_at)
        values(gen_random_uuid(),?,'TEST','Test','Private notification',now())
        """, owner.getId());
    jdbc.update("""
        insert into external_identity(id,user_id,provider,provider_subject,provider_email,email_verified,created_at,updated_at)
        values(?,?,'GOOGLE',?,?,true,now(),now())
        """, identity, owner.getId(), "google-" + identity, owner.getEmail());
    jdbc.update("""
        insert into google_login_session(id,nonce_hash,browser_hash,expires_at,status,google_subject,google_email)
        values(gen_random_uuid(),'nonce','browser',now()+interval '1 hour','REGISTRATION_REQUIRED',?,?)
        """, "google-" + identity, "older-google-email@example.test");
    jdbc.update("""
        insert into password_reset_otp(user_id,code_hash,expires_at,last_sent_at,auth_version)
        values(?,'hash',now()+interval '1 hour',now(),0)
        """, owner.getId());
    call(admin, delete("/admin/users/" + owner.getId()), confirmation(owner), 200);
    assertThat(users.findById(owner.getId())).isEmpty();
    assertThat(users.findById(other.getId())).isPresent();
    assertThat(jdbc.queryForObject("select user_id from brand_profile where id=?", UUID.class, brand)).isNull();
    for (String table : List.of("auth_session", "refresh_token", "external_identity", "password_reset_otp",
        "meta_oauth_session", "tiktok_oauth_session", "notification"))
      assertThat(jdbc.queryForObject("select count(*) from " + table + " where user_id=?", Long.class, owner.getId())).isZero();
    assertThat(jdbc.queryForObject("select count(*) from google_login_session where google_email=?", Long.class, owner.getEmail())).isZero();
    assertThat(jdbc.queryForObject("select count(*) from google_login_session where google_subject=?", Long.class, "google-" + identity)).isZero();
    assertThat(jdbc.queryForObject("select count(*) from payment where brand_profile_id=?", Long.class, brand)).isEqualTo(1);
    assertThat(jdbc.queryForObject("select count(*) from collaboration_contract cc join collaboration c on c.id=cc.collaboration_id join campaign p on p.id=c.campaign_id where p.brand_profile_id=? and cc.status='SIGNED'", Long.class, brand)).isEqualTo(1);
    assertThat(jdbc.queryForObject("select author_id from cooperation_proposal p join cooperation_deal d on d.id=p.deal_id join campaign c on c.id=d.campaign_id where c.brand_profile_id=?", UUID.class, brand)).isNull();
    for (String table : List.of("collaboration_submission", "collaboration_content_review"))
      assertThat(jdbc.queryForObject("select x.actor_id from " + table + " x join collaboration_deliverable d on d.id=x.deliverable_id join collaboration cl on cl.id=d.collaboration_id join campaign c on c.id=cl.campaign_id where c.brand_profile_id=?", UUID.class, brand)).isNull();
    assertThat(jdbc.queryForObject("select count(*) from audit_log where action='DELETE_USER' and entity_id=? and user_id=?", Long.class, owner.getId(), admin.getId())).isEqualTo(1);
    assertThat(jdbc.queryForObject("select count(*) from public_creator_metric m join shortlist_item s on s.creator_id=m.creator_id join campaign c on c.id=s.campaign_id where c.brand_profile_id=? and m.quality_reviewed_by is null and m.quality_reviewed_at is not null", Long.class, brand)).isEqualTo(1);
    callToken(oldSession.path("accessToken").asText(), get("/auth/me"), null, 401);
    call(null, post("/auth/refresh"), Map.of("refreshToken", oldSession.path("refreshToken").asText()), 401);
    call(admin, get("/brands/" + brand), null, 200);
    call(other, get("/brands/" + brand), null, 403);

    call(null, post("/auth/register"), Map.of("email", owner.getEmail(), "password", "Password123!",
        "fullName", "New account", "phoneNumber", "0912345678", "policyAcceptance", TestAuthHttp.acceptance()), 201);
    var fresh = users.findByEmail(owner.getEmail()).orElseThrow();
    assertThat(fresh.getId()).isNotEqualTo(owner.getId());
    fresh.setEmailVerified(true);
    users.saveAndFlush(fresh);
    call(fresh, get("/brands/" + brand), null, 403);
    assertThat(jdbc.queryForObject("select id from brand_profile where user_id=?", UUID.class, fresh.getId())).isNotEqualTo(brand);
    // Re-registering the email must not transfer old business records to the new User.
    assertThat(jdbc.queryForObject("select user_id from brand_profile where id=?", UUID.class, brand)).isNull();

    // The FK anonymization exception never permits ordinary history edits or deletes.
    assertThatThrownBy(() -> jdbc.update("update cooperation_proposal set terms='tampered' where author_id is null"))
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(() -> jdbc.update("delete from collaboration_submission where actor_id is null"))
        .isInstanceOf(DataAccessException.class);
  }

  @Test
  void creatorDeletionReleasesChannelsAndRevokesCredentialsWithoutDeletingCatalog() throws Exception {
    var admin = account(Role.ADMIN);
    var owner = account(Role.CREATOR);
    UUID master = UUID.randomUUID(), channel = UUID.randomUUID();
    jdbc.update("insert into creator_master(id,user_id,canonical_name) values(?,?,'Retained identity')", master, owner.getId());
    jdbc.update("insert into creator(id,platform,external_id,user_name,master_id,source_type,authorized_at,created_at,updated_at) values(?,'TIKTOK',?,'Owner',?,'AUTHORIZED',now(),now(),now())", channel, channel.toString(), master);
    jdbc.update("insert into creator_account_verification(id,creator_id,verified_by_user_id,access_token_encrypted,created_at,updated_at) values(gen_random_uuid(),?,?,'secret',now(),now())", channel, owner.getId());
    jdbc.update("insert into creator_claim(id,creator_id,claimant_id,evidence_urls,note,status,created_at,updated_at) values(gen_random_uuid(),?,?,'[]','Evidence','APPROVED',now(),now())", channel, owner.getId());
    jdbc.update("insert into creator_channel_metric_grant(creator_id,master_id,authorized_at,revision,credential,status) values(?,?,now(),gen_random_uuid(),'secret','ACTIVE')", channel, master);
    call(admin, delete("/admin/users/" + owner.getId()), confirmation(owner), 200);
    assertThat(jdbc.queryForObject("select source_type from creator where id=?", String.class, channel)).isEqualTo("PUBLIC");
    assertThat(jdbc.queryForObject("select master_id from creator where id=?", UUID.class, channel)).isNull();
    assertThat(jdbc.queryForObject("select user_id from creator_master where id=?", UUID.class, master)).isNull();
    assertThat(jdbc.queryForObject("select access_token_encrypted from creator_account_verification where creator_id=?", String.class, channel)).isNull();
    assertThat(jdbc.queryForObject("select count(*) from creator_channel_metric_grant where creator_id=?", Long.class, channel)).isZero();
    assertThat(jdbc.queryForObject("select status from creator_claim where creator_id=?", String.class, channel)).isEqualTo("REVOKED");
    var claims = call(admin, get("/data/creator-claims").param("creatorId", channel.toString()).param("q", "Owner"), null, 200);
    assertThat(claims.path("data").path("totalElements").asLong()).isEqualTo(1);
  }

  @Test
  void rejectsNonAdminSelfDeletionWrongEmailAndInvalidReasonWithoutRemovingData() throws Exception {
    var admin = account(Role.ADMIN);
    var owner = account(Role.BRAND);
    for (Role role : List.of(Role.BRAND, Role.CREATOR, Role.DATA_MANAGER))
      call(account(role), delete("/admin/users/" + owner.getId()), confirmation(owner), 403);
    call(null, delete("/admin/users/" + owner.getId()), confirmation(owner), 401);
    call(admin, delete("/admin/users/" + admin.getId()), confirmation(admin), 400);
    call(admin, delete("/admin/users/" + owner.getId()), Map.of("email", "wrong@example.com", "reason", "Test"), 400);
    call(admin, delete("/admin/users/" + owner.getId()), Map.of("email", owner.getEmail(), "reason", " "), 400);
    call(admin, delete("/admin/users/" + UUID.randomUUID()), confirmation(owner), 404);
    assertThat(users.findById(owner.getId())).isPresent();
    assertThat(users.findById(admin.getId())).isPresent();
  }

  @Test
  void unexpectedDatabaseFailureRollsBackSessionAndGoogleCleanup() throws Exception {
    var admin = account(Role.ADMIN);
    var owner = account(Role.BRAND);
    var session = login(owner);
    UUID googleSession = UUID.randomUUID();
    jdbc.update("insert into google_login_session(id,nonce_hash,browser_hash,expires_at,google_email) values(?,'nonce','browser',now()+interval '1 hour',?)", googleSession, owner.getEmail());
    // Simulates a future table with a new RESTRICT FK not yet supported by the deletion migration.
    jdbc.execute("create table account_delete_test_blocker(user_id uuid references \"user\"(id) on delete restrict)");
    try {
      jdbc.update("insert into account_delete_test_blocker values(?)", owner.getId());
      call(admin, delete("/admin/users/" + owner.getId()), confirmation(owner), 409);
      assertThat(users.findById(owner.getId())).isPresent();
      assertThat(jdbc.queryForObject("select count(*) from google_login_session where id=?", Long.class, googleSession)).isEqualTo(1);
      callToken(session.path("accessToken").asText(), get("/auth/me"), null, 200);
      assertThat(jdbc.queryForObject("select count(*) from audit_log where action='DELETE_USER' and entity_id=?", Long.class, owner.getId())).isZero();
    } finally {
      jdbc.execute("drop table account_delete_test_blocker");
    }
  }
}
