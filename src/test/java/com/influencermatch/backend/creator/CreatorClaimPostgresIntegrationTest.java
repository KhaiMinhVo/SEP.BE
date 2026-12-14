package com.influencermatch.backend.creator;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencermatch.backend.creator.model.Creator;
import com.influencermatch.backend.creator.repository.CreatorRepository;
import com.influencermatch.backend.security.jwt.JwtTokenProvider;
import com.influencermatch.backend.user.enums.*;
import com.influencermatch.backend.user.model.User;
import com.influencermatch.backend.user.repository.UserRepository;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest(
    properties = {
      "spring.jpa.hibernate.ddl-auto=validate", "spring.flyway.enabled=true",
      "application.bootstrap-admin.enabled=false", "application.oauth2.google.enabled=false",
      "CREATOR_INGESTION_API_KEY=claim-integration-key",
          "application.auth.creator-mock.enabled=true"
    })
@AutoConfigureMockMvc
@Testcontainers
class CreatorClaimPostgresIntegrationTest {
  @org.springframework.boot.test.mock.mockito.MockBean
  com.influencermatch.backend.creator.client.CrawlerServiceClient crawler;

  @Container
  static final PostgreSQLContainer<?> postgres =
      new PostgreSQLContainer<>(
          DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url", postgres::getJdbcUrl);
    r.add("spring.datasource.username", postgres::getUsername);
    r.add("spring.datasource.password", postgres::getPassword);
  }

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper json;
  @Autowired UserRepository users;
  @Autowired CreatorRepository creators;
  @Autowired JwtTokenProvider jwt;

  @Test
  void devMockCreatesNewCreatorWithoutGoogleAndCompletesClaimFlow() throws Exception {
    var login = call(null, post("/auth/dev/creator-login"), null, 200);
    var data = json.readTree(login.getResponse().getContentAsString()).path("data");
    var owner =
        users.findById(UUID.fromString(data.path("user").path("id").asText())).orElseThrow();
    assertThat(owner.getRole()).isEqualTo(Role.CREATOR);
    assertThat(owner.getPasswordHash()).isNull();
    assertThat(owner.getEmail()).endsWith("@creator-mock.invalid");
    mvc.perform(
            get("/auth/me").header("Authorization", "Bearer " + data.path("accessToken").asText()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.role").value("CREATOR"));
    var other =
        json.readTree(
                call(null, post("/auth/dev/creator-login"), null, 200)
                    .getResponse()
                    .getContentAsString())
            .path("data");
    assertThat(other.path("user").path("id").asText()).isNotEqualTo(owner.getId().toString());
    var c = channel();
    String id = claim(owner, c);
    call(
        user(Role.DATA_MANAGER, false),
        patch("/data/creator-claims/" + id + "/review"),
        "{\"decision\":\"APPROVED\",\"reason\":\"Development fixture\",\"reviewEvidenceType\":\"ACCOUNT_SETTINGS\",\"reviewVerificationNote\":\"Checked account settings\"}",
        200);
  }

  private static final String EVIDENCE =
      "{\"evidenceUrls\":[\"https://example.com/proof\"],\"note\":\"My channel\"}";
  private static final String IMAGE_ONLY = "{\"evidenceUrls\":[],\"note\":\"My channel\"}";

  @Test
  void acceptsMixedAndImageOnlyClaimsButOnlyReviewersCanReadTheImage() throws Exception {
    var owner = user(Role.CREATOR, true);
    var manager = user(Role.DATA_MANAGER, true);
    byte[] png = pngEvidence();
    for (String payload : List.of(EVIDENCE, IMAGE_ONLY)) {
      var target = channel();
      var result = call(owner, imageClaim(target, payload, png), null, 201);
      var submitted = json.readTree(result.getResponse().getContentAsString()).path("data");
      assertThat(submitted.path("status").asText()).isEqualTo("PENDING");
      assertThat(submitted.path("evidenceUrls").size()).isEqualTo(payload.equals(EVIDENCE) ? 1 : 0);
      call(owner, imageClaim(target, payload, png), null, 409);
      String detail = "/data/creator-claims/" + submitted.path("id").asText();
      String imageId = submitted.path("evidenceImages").get(0).path("id").asText();
      String imagePath = detail + "/evidence/images/" + imageId;
      var reviewed = call(manager, get(detail), null, 200);
      var images = json.readTree(reviewed.getResponse().getContentAsString()).at("/data/evidenceImages");
      assertThat(images.size()).isEqualTo(1);
      assertThat(images.get(0).path("id").asText()).isEqualTo(imageId);
      call(owner, get(imagePath), null, 403);
      var downloaded = call(manager, get(imagePath), null, 200).getResponse();
      assertThat(downloaded.getContentType()).isEqualTo("image/png");
      assertThat(downloaded.getHeader("Cache-Control")).contains("no-store");
      assertThat(downloaded.getContentAsByteArray()).isEqualTo(png);
      call(manager, get("/data/creator-claims/" + UUID.randomUUID() + "/evidence/images/" + imageId), null, 404);
    }
  }

  @Test
  void invalidImageOrMissingEvidenceDoesNotCreateAClaim() throws Exception {
    var owner = user(Role.CREATOR, true);
    var target = channel();
    call(owner, post("/creators/" + target.getId() + "/claim"), IMAGE_ONLY, 400);
    call(owner, imageClaim(target, EVIDENCE, new byte[] {1, 2, 3}), null, 400);
    String fiveLinks = json.writeValueAsString(Map.of("note", "My channel", "evidenceUrls",
        List.of("https://example.com/1", "https://example.com/2", "https://example.com/3",
            "https://example.com/4", "https://example.com/5")));
    call(owner, imageClaim(target, fiveLinks, pngEvidence()), null, 400);
    assertThat(call(owner, get("/creator-claims/me"), null, 200).getResponse().getContentAsString())
        .doesNotContain(target.getId().toString());
    call(owner, imageClaim(target, IMAGE_ONLY, pngEvidence()), null, 201);
  }

  private static MockHttpServletRequestBuilder imageClaim(Creator target, String body, byte[] bytes) {
    return multipart("/creators/" + target.getId() + "/claim")
        .file(new MockMultipartFile("claim", "claim.json", "application/json",
            body.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
        .file(new MockMultipartFile("images", "screenshot.png", "image/png", bytes));
  }

  private static byte[] pngEvidence() throws Exception {
    var out = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", out);
    return out.toByteArray();
  }

  private User user(Role role, boolean verified) {
    String email = UUID.randomUUID() + "@example.test";
    return users.saveAndFlush(
        User.builder()
            .email(email)
            .fullName("Test")
            .role(role)
            .status(UserStatus.ACTIVE)
            .emailVerified(true)
            .build());
  }

  private Creator channel() {
    return creators.saveAndFlush(
        Creator.builder()
            .platform("TIKTOK")
            .externalId(UUID.randomUUID().toString())
            .userName("channel")
            .build());
  }

  private MvcResult call(User u, MockHttpServletRequestBuilder request, String body, int status)
      throws Exception {
    request.with(com.influencermatch.backend.support.TestAuthHttp.request(body));
    if (u != null) request.header("Authorization", "Bearer " + jwt.generateToken(u));
    if (body != null) request.contentType(MediaType.APPLICATION_JSON).content(body);
    return mvc.perform(request).andExpect(status().is(status)).andReturn();
  }

  private String claim(User u, Creator c) throws Exception {
    return json.readTree(
            call(u, post("/creators/" + c.getId() + "/claim"), EVIDENCE, 201)
                .getResponse()
                .getContentAsString())
        .path("data")
        .path("id")
        .asText();
  }

  @Test
  void reviewerSearchesAllClaimsAndReadsCurrentOwnershipProjection() throws Exception {
    var owner = user(Role.CREATOR, true);
    var reviewer = user(Role.DATA_MANAGER, true);
    var c = channel();
    String id = claim(owner, c);
    var page = json.readTree(call(reviewer, get("/data/creator-claims")
        .param("q", owner.getEmail()).param("size", "1"), null, 200).getResponse().getContentAsString()).path("data");
    assertThat(page.path("totalElements").asInt()).isEqualTo(1);
    var item = page.path("items").get(0);
    assertThat(item.path("creatorHandle").asText()).isEqualTo(c.getUserName());
    assertThat(item.path("claimantEmail").asText()).isEqualTo(owner.getEmail());
    assertThat(item.path("linkedToClaimant").asBoolean()).isFalse();
    var approved = json.readTree(call(reviewer, patch("/data/creator-claims/" + id + "/review"),
        "{\"decision\":\"APPROVED\",\"reason\":\"Checked evidence\",\"reviewEvidenceType\":\"ACCOUNT_SETTINGS\",\"reviewVerificationNote\":\"Checked account settings\"}", 200)
        .getResponse().getContentAsString()).path("data");
    assertThat(approved.path("linkedToClaimant").asBoolean()).isTrue();
    assertThat(approved.path("verification").path("environment").asText()).isEqualTo("MANUAL");
    var revoked = json.readTree(call(reviewer, post("/data/creator-claims/" + id + "/revoke"),
        "{\"reason\":\"Evidence withdrawn\"}", 200).getResponse().getContentAsString()).path("data");
    assertThat(revoked.path("linkedToClaimant").asBoolean()).isFalse();
    assertThat(revoked.path("verification").path("status").asText()).isEqualTo("UNVERIFIED");
    call(user(Role.BRAND, true), get("/data/creator-claims").param("q", owner.getEmail()), null, 403);
  }

  @Test
  void lookupReturnsExactUnclaimedChannelsOnlyToEligibleCreators() throws Exception {
    var claimant = user(Role.CREATOR, true);
    var brand = user(Role.BRAND, true);
    var reviewer = user(Role.DATA_MANAGER, true);
    var linked = call(claimant, get("/creators/portal/accounts"), null, 200);
    assertThat(json.readTree(linked.getResponse().getContentAsString()).path("data")).isEmpty();
    String handle = "Lookup" + UUID.randomUUID().toString().substring(0, 8);
    var target = creators.saveAndFlush(Creator.builder()
        .platform("FACEBOOK").externalId(UUID.randomUUID().toString()).userName("@" + handle).build());
    var owned = creators.saveAndFlush(Creator.builder()
        .platform("FACEBOOK").externalId(UUID.randomUUID().toString()).userName(handle).build());
    creators.saveAndFlush(Creator.builder()
        .platform("INSTAGRAM").externalId(UUID.randomUUID().toString()).userName(handle).build());
    String claimId = claim(claimant, owned);
    call(reviewer, patch("/data/creator-claims/" + claimId + "/review"),
        "{\"decision\":\"APPROVED\",\"reason\":\"Verified ownership\",\"reviewEvidenceType\":\"ACCOUNT_SETTINGS\",\"reviewVerificationNote\":\"Checked account settings\"}", 200);

    String path = "/creator-claims/channels/lookup";
    var found = call(claimant, get(path).param("platform", "facebook").param("q", "@" + handle.toLowerCase(Locale.ROOT)), null, 200);
    assertThat(found.getResponse().getHeader("Cache-Control")).contains("no-store");
    var matches = json.readTree(found.getResponse().getContentAsString()).path("data");
    assertThat(matches).hasSize(1);
    assertThat(matches.get(0).path("id").asText()).isEqualTo(target.getId().toString());
    assertThat(matches.get(0).has("owner")).isFalse();
    var exactId = call(claimant, get(path).param("platform", "FACEBOOK").param("q", target.getExternalId()), null, 200);
    assertThat(json.readTree(exactId.getResponse().getContentAsString()).path("data")).hasSize(1);
    var partial = call(claimant, get(path).param("platform", "FACEBOOK").param("q", handle.substring(0, 5)), null, 200);
    assertThat(json.readTree(partial.getResponse().getContentAsString()).path("data")).isEmpty();
    call(brand, get(path).param("platform", "FACEBOOK").param("q", handle), null, 403);
    call(reviewer, get(path).param("platform", "FACEBOOK").param("q", handle), null, 403);
  }

  @Test
  void completeFlowCompetingClaimsIngestionAndRevocation() throws Exception {
    var owner = user(Role.CREATOR, true);
    var other = user(Role.CREATOR, true);
    var reviewer = user(Role.DATA_MANAGER, false);
    var c = channel();
    assertThat(owner.getAuthorities()).extracting(a -> a.getAuthority()).contains("ROLE_CREATOR");
    String id = claim(owner, c);
    String competing = claim(other, c);
    call(
        owner,
        patch("/data/creator-claims/" + id + "/review"),
        "{\"decision\":\"APPROVED\",\"reason\":\"Verified\",\"reviewEvidenceType\":\"ACCOUNT_SETTINGS\",\"reviewVerificationNote\":\"Checked account settings\"}",
        403);
    call(
        reviewer,
        patch("/data/creator-claims/" + id + "/review"),
        "{\"decision\":\"APPROVED\",\"reason\":\"Verified\",\"reviewEvidenceType\":\"ACCOUNT_SETTINGS\",\"reviewVerificationNote\":\"Checked account settings\"}",
        200);
    var competitor = call(reviewer, get("/data/creator-claims/" + competing), null, 200);
    assertThat(
            json.readTree(competitor.getResponse().getContentAsString())
                .path("data")
                .path("status")
                .asText())
        .isEqualTo("REJECTED");
    mvc.perform(
            get("/creators/" + c.getId())
                .header("Authorization", "Bearer " + jwt.generateToken(owner)))
        .andExpect(jsonPath("$.data.sourceType").value("AUTHORIZED"))
        .andExpect(jsonPath("$.data.verifiedByInfluencerMatch").value(true));
    mvc.perform(
            post("/creators/ingest")
                .header("X-Service-Key", "claim-integration-key")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    json.writeValueAsString(
                        Map.of(
                            "platform",
                            c.getPlatform(),
                            "externalId",
                            c.getExternalId(),
                            "userName",
                            "updated"))))
        .andExpect(status().isOk());
    assertThat(creators.findById(c.getId()).orElseThrow().getSourceType().name())
        .isEqualTo("AUTHORIZED");
    call(
        reviewer,
        post("/data/creator-claims/" + id + "/revoke"),
        "{\"reason\":\"Ownership withdrawn\"}",
        200);
    assertThat(creators.findById(c.getId()).orElseThrow().getSourceType().name())
        .isEqualTo("PUBLIC");
    claim(other, c);
  }

  @Test
  void validationAndClaimAccess() throws Exception {
    var owner = user(Role.CREATOR, true);
    var c = channel();
    String path = "/creators/" + c.getId() + "/claim";
    call(null, post(path), EVIDENCE, 401);
    call(user(Role.BRAND, false), post(path), EVIDENCE, 403);
    var pending = user(Role.CREATOR, false);
    pending.setEmailVerified(false);
    users.saveAndFlush(pending);
    call(pending, post(path), EVIDENCE, 401);
    call(owner, post(path), "{\"evidenceUrls\":[],\"note\":\"\"}", 400);
    call(owner, post("/creators/" + UUID.randomUUID() + "/claim"), EVIDENCE, 404);
    claim(owner, c);
    call(owner, post(path), EVIDENCE, 409);
  }

  @Test
  void concurrentReviewsHaveOneWinner() throws Exception {
    var c = channel();
    var reviewer = user(Role.ADMIN, false);
    var ids = List.of(claim(user(Role.CREATOR, true), c), claim(user(Role.CREATOR, true), c));
    var start = new CountDownLatch(1);
    try (var pool = Executors.newFixedThreadPool(2)) {
      List<Future<Integer>> results = new ArrayList<>();
      for (String id : ids)
        results.add(
            pool.submit(
                () -> {
                  start.await();
                  return mvc.perform(
                          patch("/data/creator-claims/" + id + "/review")
                              .header("Authorization", "Bearer " + jwt.generateToken(reviewer))
                              .contentType(MediaType.APPLICATION_JSON)
                              .content("{\"decision\":\"APPROVED\",\"reason\":\"Verified\",\"reviewEvidenceType\":\"ACCOUNT_SETTINGS\",\"reviewVerificationNote\":\"Checked account settings\"}"))
                      .andReturn()
                      .getResponse()
                      .getStatus();
                }));
      start.countDown();
      assertThat(
              List.of(
                  results.get(0).get(30, TimeUnit.SECONDS),
                  results.get(1).get(30, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(200, 409);
    }
  }

  @Autowired com.influencermatch.backend.auth.repository.ExternalIdentityRepository identities;
  @Autowired com.influencermatch.backend.creator.repository.CreatorClaimRepository claimRepository;
  @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

  @Test
  void claimEvidenceIsPrivateAcrossCreatorsAndPublicProfile() throws Exception {
    var owner = user(Role.CREATOR, true);
    var other = user(Role.CREATOR, true);
    var c = channel();
    String id = claim(owner, c);
    var own =
        json.readTree(
                call(owner, get("/creator-claims/me"), null, 200)
                    .getResponse()
                    .getContentAsString())
            .path("data");
    assertThat(own.path("items").size()).isEqualTo(1);
    assertThat(own.path("items").get(0).path("id").asText()).isEqualTo(id);
    assertThat(own.path("items").get(0).path("evidenceUrls").size()).isEqualTo(1);
    var foreign =
        json.readTree(
                call(other, get("/creator-claims/me"), null, 200)
                    .getResponse()
                    .getContentAsString())
            .path("data");
    assertThat(foreign.path("items").size()).isZero();
    call(other, get("/data/creator-claims/" + id), null, 403);
    var profile =
        call(other, get("/creators/" + c.getId()), null, 200).getResponse().getContentAsString();
    assertThat(profile).doesNotContain("evidenceUrls", "claimantId", "My channel");
  }

  @Test
  void unverifiedEmailCannotAuthenticateForClaim() throws Exception {
    var owner = user(Role.CREATOR, false);
    var c = channel();
    owner.setEmailVerified(false);
    users.saveAndFlush(owner);
    call(owner, post("/creators/" + c.getId() + "/claim"), EVIDENCE, 401);
    assertThat(
            claimRepository.existsByCreatorIdAndClaimantIdAndStatus(
                c.getId(),
                owner.getId(),
                com.influencermatch.backend.creator.enums.CreatorClaimStatus.PENDING))
        .isFalse();
    assertThat(creators.findById(c.getId()).orElseThrow().getOwner()).isNull();
  }

  @Test
  void rejectedClaimCanBeResubmittedAndOnlyReviewerCanDecide() throws Exception {
    var owner = user(Role.CREATOR, true);
    var c = channel();
    String id = claim(owner, c);
    String approve = "{\"decision\":\"APPROVED\",\"reason\":\"Not allowed\",\"reviewEvidenceType\":\"ACCOUNT_SETTINGS\",\"reviewVerificationNote\":\"Checked account settings\"}";
    for (var actor : List.of(owner, user(Role.BRAND, false))) {
      call(actor, patch("/data/creator-claims/" + id + "/review"), approve, 403);
      call(
          actor,
          post("/data/creator-claims/" + id + "/revoke"),
          "{\"reason\":\"Not allowed\"}",
          403);
    }
    var manager = user(Role.DATA_MANAGER, false);
    call(
        manager,
        patch("/data/creator-claims/" + id + "/review"),
        "{\"decision\":\"REJECTED\",\"reason\":\"More evidence required\",\"reviewEvidenceType\":\"ACCOUNT_SETTINGS\",\"reviewVerificationNote\":\"Checked account settings\"}",
        200);
    assertThat(creators.findById(c.getId()).orElseThrow().getSourceType().name())
        .isEqualTo("PUBLIC");
    String resubmitted = claim(owner, c);
    assertThat(resubmitted).isNotEqualTo(id);
    assertThat(claimRepository.findById(UUID.fromString(id)).orElseThrow().getStatus().name())
        .isEqualTo("REJECTED");
    assertThat(
            claimRepository.findById(UUID.fromString(resubmitted)).orElseThrow().getStatus().name())
        .isEqualTo("PENDING");
  }

  @Test
  void claimantPromotedToDataManagerStillCannotReviewOwnClaim() throws Exception {
    var claimant = user(Role.CREATOR, true);
    String id = claim(claimant, channel());
    claimant.setRole(Role.DATA_MANAGER);
    var promoted = users.saveAndFlush(claimant);
    var request =
        """
        {"decision":"REJECTED","reason":"Self-review check",
         "reviewEvidenceType":"NO_VALID_EVIDENCE","reviewVerificationNote":"Reviewed the link"}
        """;

    var response = call(promoted, patch("/data/creator-claims/" + id + "/review"), request, 403);

    assertThat(response.getResponse().getContentAsString())
        .contains("You cannot review your own claim");
    assertThat(claimRepository.findById(UUID.fromString(id)).orElseThrow().getStatus().name())
        .isEqualTo("PENDING");
  }

  @Test
  void missingChannelAndClaimReturn404WithoutAudits() throws Exception {
    var owner = user(Role.CREATOR, true);
    var reviewer = user(Role.DATA_MANAGER, false);
    var id = UUID.randomUUID();
    long count = jdbc.queryForObject("select count(*) from audit_log", Long.class);
    call(owner, post("/creators/" + id + "/claim"), EVIDENCE, 404);
    call(reviewer, get("/data/creator-claims/" + id), null, 404);
    call(
        reviewer,
        post("/data/creator-claims/" + id + "/revoke"),
        json.writeValueAsString(Map.of("reason", "Missing claim")),
        404);
    assertThat(jdbc.queryForObject("select count(*) from audit_log", Long.class)).isEqualTo(count);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from creator_claim where claimant_id=?",
                Long.class,
                owner.getId()))
        .isZero();
  }

  @Test
  void authorizedChannelRejectsNewClaims() throws Exception {
    var owner = user(Role.CREATOR, true);
    var channel = channel();
    String id = claim(owner, channel);
    call(
        user(Role.ADMIN, false),
        patch("/data/creator-claims/" + id + "/review"),
        json.writeValueAsString(Map.of("decision", "APPROVED", "reason", "Verified", "reviewEvidenceType", "ACCOUNT_SETTINGS", "reviewVerificationNote", "Checked account settings")),
        200);
    call(user(Role.CREATOR, true), post("/creators/" + channel.getId() + "/claim"), EVIDENCE, 409);
    assertThat(
            jdbc.queryForObject(
                "select m.user_id from creator c join creator_master m on m.id=c.master_id where"
                    + " c.id=?",
                UUID.class,
                channel.getId()))
        .isEqualTo(owner.getId());
  }
}
