package com.influencermatch.backend.support;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.*;
import com.influencermatch.backend.security.jwt.JwtTokenProvider;
import com.influencermatch.backend.user.enums.Role;
import com.influencermatch.backend.user.model.User;
import com.influencermatch.backend.user.repository.UserRepository;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * One disposable database per JVM shared by domain suites; fixtures use unique owners/IDs.
 * Testcontainers/Ryuk cleans up the singleton at JVM exit, avoiding cached contexts with stopped
 * DBs.
 */
@SpringBootTest(
    properties = {
      "spring.jpa.hibernate.ddl-auto=validate",
      "spring.flyway.enabled=true",
      "application.vnpay.reconciliation-enabled=false",
      "application.vnpay.refund-enabled=false",
      "application.bootstrap-admin.enabled=false",
      "application.oauth2.google.enabled=false",
      "application.auth.creator-mock.enabled=false",
      "application.claim-email.dispatch-enabled=false",
      // Worker tests claim jobs explicitly; background dispatch would race their leases.
      // The after-commit suites enable each dispatcher and mock its worker explicitly.
      "application.brand-embedding.enabled=false",
      "application.campaign-embedding.enabled=false",
      "application.meta.cleanup-enabled=false",
      "application.tiktok.cleanup-enabled=false",
      "application.claim-email.encryption-key=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=",
      "spring.jpa.show-sql=false"
    })
@ActiveProfiles("dev")
@AutoConfigureMockMvc
public abstract class PostgresApiTestSupport {
  // This unrelated periodic job must not observe a Clock mock after per-test reset.
  // Real session validation/expiry and Google request-time cleanup remain enabled.
  @org.springframework.boot.test.mock.mockito.MockBean
  protected com.influencermatch.backend.auth.service.AuthSessionCleanup authCleanup;

  // No domain suite may dispatch a real crawler job; TikTok fixtures stub resolver responses.
  @org.springframework.boot.test.mock.mockito.MockBean
  protected com.influencermatch.backend.creator.client.CrawlerServiceClient crawler;

  @org.springframework.boot.test.mock.mockito.MockBean
  protected com.influencermatch.backend.notification.service.NotificationEmailSender notificationEmailSender;

  private static final PostgreSQLContainer<?> DB =
      new PostgreSQLContainer<>(
          DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

  static {
    DB.start();
  }

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url", DB::getJdbcUrl);
    r.add("spring.datasource.username", DB::getUsername);
    r.add("spring.datasource.password", DB::getPassword);
  }

  @Autowired protected MockMvc mvc;
  @Autowired protected ObjectMapper json;
  @Autowired protected UserRepository users;
  @Autowired protected PasswordEncoder encoder;
  @Autowired protected JwtTokenProvider jwt;

  protected void evaluatedShortlist(User brand, UUID campaign, List<UUID> creators) throws Exception {
    for (UUID creator : creators)
      jdbc.update("insert into shortlist_item(id,campaign_id,creator_id,user_id,priority,added_at,status,source) values(gen_random_uuid(),?,?,?,'MEDIUM',now(),'SAVED','MANUAL_DISCOVERY') on conflict(campaign_id,creator_id) do update set status='SAVED'", campaign, creator, brand.getId());
    var ids = jdbc.queryForList("select creator_id from shortlist_item where campaign_id=? and status<>'REMOVED'", UUID.class, campaign);
    var snapshot = json.writeValueAsString(Map.of("candidates", ids.stream().map(id -> Map.of("creatorId", id, "recommendationTier", "HISTORY_SUPPORTED")).toList()));
    jdbc.update("insert into recommendation_run(id,campaign_id,brand_profile_id,context_version,status,candidates_count,created_at,scoring_snapshot) values(gen_random_uuid(),?,(select brand_profile_id from campaign where id=?),1,'COMPLETED',?,now(),?::jsonb)", campaign, campaign, ids.size(), snapshot);
  }
  @Autowired protected JdbcTemplate jdbc;

  @org.junit.jupiter.api.BeforeEach
  void clearAuthenticationBeforeFixtureSetup() {
    org.springframework.security.core.context.SecurityContextHolder.clearContext();
  }

  protected User account(Role role) {
    var user = TestActors.user(role);
    user.setId(null);
    user.setPasswordHash(encoder.encode("Password123!"));
    return users.saveAndFlush(user);
  }

  protected JsonNode call(User user, MockHttpServletRequestBuilder req, Object body, int expected)
      throws Exception {
    return callToken(user == null ? null : jwt.generateToken(user), req, body, expected);
  }

  protected JsonNode callToken(
      String token, MockHttpServletRequestBuilder req, Object body, int expected) throws Exception {
    if (token != null) req.header("Authorization", "Bearer " + token);
    if (body != null)
      req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body));
    var result =
        mvc.perform(
                req.with(TestAuthHttp.request(body))
                    .with(TestBrandHttp.revision(mvc))
                    .with(TestCampaignHttp.revision(mvc)))
            .andExpect(status().is(expected))
            .andReturn()
            .getResponse();
    return result.getContentAsString().isEmpty()
        ? json.nullNode()
        : TestAuthHttp.read(result, json);
  }

  protected JsonNode login(User user) throws Exception {
    return call(
            null,
            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/auth/login"),
            Map.of("email", user.getEmail(), "password", "Password123!"),
            200)
        .path("data");
  }

  protected UUID createBrand(User user) throws Exception {
    return UUID.fromString(
        call(
                user,
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/brands"),
                Map.of("businessName", "Test Brand"),
                201)
            .path("data")
            .path("id")
            .asText());
  }

  protected Map<String, Object> campaignBody() {
    var body = new HashMap<String, Object>();
    body.put("name", "Test Campaign");
    body.put("productService", "Product");
    body.put("brief", "Campaign brief");
    body.put("creatorMode", "SINGLE");
    body.put("targetCreatorCount", 1);
    body.put("totalBudget", 1000000);
    body.put("currency", "VND");
    body.put("startDate", "2026-11-01");
    body.put("endDate", "2026-12-01");
    body.put(
        "deliverables",
        List.of(Map.of("platform", "TIKTOK", "contentType", "Review", "quantity", 1)));
    body.put("objective", "AWARENESS");
    body.put("platforms", List.of("TIKTOK"));
    body.put("niches", List.of("Beauty"));
    return body;
  }

  protected UUID shortlistedCreator(UUID campaignId, User owner) {
    UUID creator = UUID.randomUUID();
    jdbc.update("insert into creator(id,platform,external_id,user_name,created_at,updated_at)"
        + " values(?,'TIKTOK',?,'Shortlist fixture',now(),now())", creator, creator.toString());
    jdbc.update("insert into shortlist_item(id,campaign_id,creator_id,user_id,priority,added_at,status,source)"
        + " values(?,?,?,?,'MEDIUM',now(),'SAVED','MANUAL_DISCOVERY')",
        UUID.randomUUID(), campaignId, creator, owner.getId());
    return creator;
  }

  protected UUID createCampaign(User user, UUID brand) throws Exception {
    grantCampaignSubscription(brand, 100);
    return UUID.fromString(
        call(
                user,
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                    "/brands/" + brand + "/campaigns"),
                campaignBody(),
                201)
            .path("data")
            .path("id")
            .asText());
  }

  /** Positive campaign fixtures satisfy the new subscription precondition explicitly. */
  protected UUID grantCampaignSubscription(UUID brand, int campaignQuota) {
    UUID plan = UUID.randomUUID(), subscription = UUID.randomUUID();
    jdbc.update(
        "insert into"
            + " plan(id,plan_name,price,currency,duration_days,campaign_quota,ai_recommendation_quota,refresh_quota,status,created_at)"
            + " values(?,?,0,'VND',365,?,100,100,'ACTIVE',now())",
        plan,
        "campaign-fixture-" + plan,
        campaignQuota);
    java.time.LocalDate today = java.time.LocalDate.now();
    jdbc.update(
        "insert into"
            + " subscription(id,brand_profile_id,plan_id,start_date,expiration_date,status,used_campaign_quota,used_ai_quota,used_refresh_quota,"
            + "purchased_plan_name,purchased_price,purchased_currency,purchased_duration_days,purchased_campaign_quota,purchased_recommendation_quota,purchased_refresh_quota)"
            + " select ?,?,?,?,?,'ACTIVE',0,0,0,plan_name,price,currency,duration_days,campaign_quota,ai_recommendation_quota,refresh_quota from plan where id=?",
        subscription,
        brand,
        plan,
        today,
        today.plusDays(365),
        plan);
    return subscription;
  }
}
