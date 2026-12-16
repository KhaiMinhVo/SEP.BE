package com.influencermatch.backend.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.influencermatch.backend.billing.enums.PaymentStatus;
import com.influencermatch.backend.billing.enums.PlanStatus;
import com.influencermatch.backend.billing.enums.SubscriptionStatus;
import com.influencermatch.backend.billing.model.Payment;
import com.influencermatch.backend.billing.model.Plan;
import com.influencermatch.backend.billing.model.Subscription;
import com.influencermatch.backend.billing.repository.PaymentRepository;
import com.influencermatch.backend.billing.repository.PlanRepository;
import com.influencermatch.backend.billing.repository.SubscriptionRepository;
import com.influencermatch.backend.billing.utils.VnPayUtil;
import com.influencermatch.backend.brand.enums.Platform;
import com.influencermatch.backend.brand.model.BrandProfile;
import com.influencermatch.backend.brand.repository.BrandProfileRepository;
import com.influencermatch.backend.campaign.dto.CampaignDeliverable;
import com.influencermatch.backend.campaign.dto.CampaignRequest;
import com.influencermatch.backend.campaign.enums.CampaignObjective;
import com.influencermatch.backend.campaign.enums.CreatorMode;
import com.influencermatch.backend.config.VnPayConfig;
import com.influencermatch.backend.creator.enums.CreatorSourceType;
import com.influencermatch.backend.creator.enums.MetricDataStatus;
import com.influencermatch.backend.creator.model.Creator;
import com.influencermatch.backend.creator.model.PublicCreatorMetric;
import com.influencermatch.backend.creator.repository.CreatorRepository;
import com.influencermatch.backend.creator.repository.PublicCreatorMetricRepository;
import com.influencermatch.backend.support.PostgresApiTestSupport;
import com.influencermatch.backend.user.enums.Role;
import com.influencermatch.backend.user.model.User;
import io.jsonwebtoken.Jwts;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Automated PostgreSQL + Testcontainers verification for the remaining Manual Integration Test Cases
 * (WF-00, WF-01, WF-05, WF-06, SP-01) including p95 performance, RBAC coverage, security hashes,
 * VNPay HMAC-SHA512 callbacks, and exact boundary validations.
 */
class ManualIntegrationGapVerificationPostgresTest extends PostgresApiTestSupport {

  @Autowired private BrandProfileRepository brands;
  @Autowired private CreatorRepository creators;
  @Autowired private PublicCreatorMetricRepository metrics;
  @Autowired private VnPayConfig vnPayProperties;
  @Autowired private PlanRepository planRepo;
  @Autowired private SubscriptionRepository subRepo;
  @Autowired private PaymentRepository paymentRepo;

  private BrandProfile createBrand(User owner, String name) {
    BrandProfile bp =
        brands.saveAndFlush(
            BrandProfile.builder()
                .user(owner)
                .businessName(name)
                .industry("Beauty")
                .website("https://brand.example")
                .build());
    grantSubscription(bp, SubscriptionStatus.ACTIVE);
    return bp;
  }

  private Subscription grantSubscription(BrandProfile bp, SubscriptionStatus status) {
    Plan plan =
        planRepo.saveAndFlush(
            Plan.builder()
                .planName("Test Plan " + UUID.randomUUID().toString().substring(0, 6))
                .price(BigDecimal.valueOf(100_000))
                .currency("VND")
                .durationDays(30)
                .campaignQuota(20)
                .recommendationQuota(100)
                .refreshQuota(20)
                .status(PlanStatus.ACTIVE)
                .createdAt(LocalDateTime.now())
                .build());
    return subRepo.saveAndFlush(
        Subscription.builder()
            .brandProfile(bp)
            .plan(plan)
            .startDate(LocalDate.now())
            .expirationDate(LocalDate.now().plusDays(30))
            .status(status)
            .purchasedPlanName(plan.getPlanName())
            .purchasedPrice(plan.getPrice())
            .purchasedCurrency(plan.getCurrency())
            .purchasedDurationDays(plan.getDurationDays())
            .purchasedCampaignQuota(plan.getCampaignQuota())
            .purchasedRecommendationQuota(plan.getRecommendationQuota())
            .purchasedRefreshQuota(plan.getRefreshQuota())
            .build());
  }

  private Creator createBeautyCreator(String handle, long followers, String platform) {
    Creator c =
        creators.saveAndFlush(
            Creator.builder()
                .platform(platform)
                .externalId("ext_" + UUID.randomUUID())
                .userName(handle)
                .displayName("Display " + handle)
                .sourceType(CreatorSourceType.PUBLIC)
                .isStableId(true)
                .build());
    metrics.saveAndFlush(
        PublicCreatorMetric.builder()
            .creator(c)
            .followers(followers)
            .avgViews(BigDecimal.valueOf(25_000))
            .avgLikes(BigDecimal.valueOf(1_500))
            .avgComments(BigDecimal.valueOf(120))
            .avgShares(BigDecimal.valueOf(40))
            .engagementRate(BigDecimal.valueOf(0.06))
            .niche("Làm đẹp")
            .category("BEAUTY")
            .freshnessStatus(MetricDataStatus.FRESH)
            .collectedAt(LocalDateTime.now())
            .observedAt(LocalDateTime.now())
            .build());
    return c;
  }

  private CampaignRequest validCampaignRequest(String name) {
    return new CampaignRequest(
        name,
        "Kem chống nắng",
        CampaignObjective.AWARENESS,
        List.of("Sinh viên"),
        "Short Video",
        LocalDate.now().plusDays(5),
        LocalDate.now().plusDays(35),
        List.of(Platform.TIKTOK),
        List.of("Làm đẹp"),
        List.of("Hồ Chí Minh"),
        10_000L,
        500_000L,
        null,
        null,
        "Review kem chống nắng kiềm dầu cho sinh viên.",
        CreatorMode.MULTI,
        3,
        List.of(new CampaignDeliverable(Platform.TIKTOK, "Short Video", 1)),
        BigDecimal.valueOf(15_000_000),
        "VND",
        BigDecimal.valueOf(1_000_000),
        BigDecimal.valueOf(5_000_000),
        null);
  }

  private UUID createReadyCampaign(User brandUser, BrandProfile brand, String name) throws Exception {
    JsonNode created =
        call(
            brandUser,
            post("/brands/" + brand.getId() + "/campaigns"),
            validCampaignRequest(name),
            201);
    UUID campaignId = UUID.fromString(created.path("data").path("id").asText());
    long rev = created.path("data").path("campaignRevision").asLong();
    call(
        brandUser,
        patch("/campaigns/" + campaignId + "/status")
            .header("If-Match", "\"campaign:" + campaignId + ":r" + rev + "\""),
        Map.of("status", "READY_FOR_DISCOVERY", "reason", "Integration test ready"),
        200);
    return campaignId;
  }

  @Test
  void tc009_tc010_expiredAndModifiedTokensAreRejected() throws Exception {
    User brand = account(Role.BRAND);
    String validToken = jwt.generateToken(brand);
    callToken(validToken, get("/auth/me"), null, 200);

    // TC-009: Expired access token
    SecretKey key = (SecretKey) ReflectionTestUtils.invokeMethod(jwt, "getSigningKey");
    String expiredToken =
        Jwts.builder()
            .subject(brand.getId().toString())
            .claim("userId", brand.getId().toString())
            .claim("email", brand.getEmail())
            .claim("role", brand.getRole().name())
            .claim("type", "access")
            .issuedAt(Date.from(Instant.now().minusSeconds(3600)))
            .expiration(Date.from(Instant.now().minusSeconds(60)))
            .signWith(key)
            .compact();
    callToken(expiredToken, get("/auth/me"), null, 401);

    // TC-010: Tampered signature token
    char last = validToken.charAt(validToken.length() - 1);
    String tamperedToken =
        validToken.substring(0, validToken.length() - 1) + (last == 'A' ? 'B' : 'A');
    callToken(tamperedToken, get("/auth/me"), null, 401);
  }

  @Test
  void tc023_fullNameBoundary_120Accepted_121Rejected() throws Exception {
    User brand = account(Role.BRAND);
    String name120 = "A".repeat(120);
    JsonNode ok = call(brand, patch("/auth/me"), Map.of("fullName", name120), 200);
    assertThat(ok.path("data").path("fullName").asText()).isEqualTo(name120);

    String name121 = "B".repeat(121);
    call(brand, patch("/auth/me"), Map.of("fullName", name121), 400);
    assertThat(users.findById(brand.getId()).orElseThrow().getFullName()).isEqualTo(name120);
  }

  @Test
  void tc229_protectedEndpointRbacCoverageMatrix() throws Exception {
    User brand = account(Role.BRAND);
    BrandProfile bp = createBrand(brand, "RBAC Brand");
    User creator = account(Role.CREATOR);
    User manager = account(Role.DATA_MANAGER);
    User admin = account(Role.ADMIN);

    // Unauthenticated -> 401
    call(null, get("/brands/me"), null, 401);
    call(null, get("/data/crawl-fields"), null, 401);
    call(null, get("/admin/system-status"), null, 401);
    call(null, get("/creators/portal/profile"), null, 401);
    call(null, get("/billing/payments"), null, 401);

    // Wrong role -> 403
    call(creator, get("/brands/me"), null, 403);
    call(brand, get("/data/crawl-fields"), null, 403);
    call(brand, get("/admin/system-status"), null, 403);
    call(brand, get("/creators/portal/profile"), null, 403);
    call(creator, get("/billing/payments"), null, 403);
    call(creator, post("/brands/" + bp.getId() + "/campaigns"), validCampaignRequest("Nope"), 403);

    // Authorized role -> 200
    call(brand, get("/brands/" + bp.getId() + "/campaigns"), null, 200);
    call(manager, get("/data/crawl-fields"), null, 200);
    call(admin, get("/admin/users?page=0&size=5"), null, 200);
    call(creator, get("/creators/portal/profile"), null, 200);
    call(brand, get("/billing/payments"), null, 200);
  }

  @Test
  void tc035_tc036_tc037_tc038_tc222_discoveryPaginationAuthP95AndCrossBrand() throws Exception {
    User brandA = account(Role.BRAND);
    BrandProfile bpA = createBrand(brandA, "Brand A");
    User brandB = account(Role.BRAND);
    createBrand(brandB, "Brand B");

    createBeautyCreator("disc_koc_1_" + UUID.randomUUID().toString().substring(0, 6), 50_000L, "TIKTOK");
    createBeautyCreator("disc_koc_2_" + UUID.randomUUID().toString().substring(0, 6), 75_000L, "TIKTOK");
    createBeautyCreator("disc_koc_3_" + UUID.randomUUID().toString().substring(0, 6), 90_000L, "TIKTOK");

    UUID campaignId = createReadyCampaign(brandA, bpA, "Discovery P95 Campaign");

    // TC-036: Unauthenticated discovery -> 401
    call(null, get("/campaigns/" + campaignId + "/discover"), null, 401);

    // TC-222: Cross-brand discovery -> 403/404
    mvc.perform(
            get("/campaigns/" + campaignId + "/discover")
                .header("Authorization", "Bearer " + jwt.generateToken(brandB)))
        .andExpect(status().is4xxClientError());

    // TC-035: Negative page & zero size normalized
    JsonNode norm =
        call(brandA, get("/campaigns/" + campaignId + "/discover?page=-1&size=0"), null, 200);
    assertThat(norm.path("data").path("page").asInt()).isEqualTo(0);
    assertThat(norm.path("data").path("size").asInt()).isGreaterThanOrEqualTo(1);

    // TC-037: Page size = 1
    JsonNode pageOne =
        call(brandA, get("/campaigns/" + campaignId + "/discover?page=0&size=1"), null, 200);
    assertThat(pageOne.path("data").path("size").asInt()).isEqualTo(1);
    assertThat(pageOne.path("data").path("items").size()).isLessThanOrEqualTo(1);

    // TC-038: Measure Discovery p95 <= 1500ms across 20 sequential requests
    String tokenA = jwt.generateToken(brandA);
    for (int w = 0; w < 2; w++) {
      mvc.perform(
              get("/campaigns/" + campaignId + "/discover?page=0&size=10")
                  .header("Authorization", "Bearer " + tokenA))
          .andExpect(status().isOk());
    }
    List<Double> latenciesMs = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
      long t0 = System.nanoTime();
      mvc.perform(
              get("/campaigns/" + campaignId + "/discover?page=0&size=10")
                  .header("Authorization", "Bearer " + tokenA))
          .andExpect(status().isOk());
      long t1 = System.nanoTime();
      latenciesMs.add((t1 - t0) / 1_000_000.0);
    }
    Collections.sort(latenciesMs);
    int p95Idx = (int) Math.ceil(0.95 * latenciesMs.size()) - 1;
    double p95Ms = latenciesMs.get(Math.max(0, p95Idx));
    System.out.printf(Locale.ROOT, "TC038_DISCOVERY_P95_MS=%.2f (n=%d)%n", p95Ms, latenciesMs.size());
    assertThat(p95Ms).isLessThanOrEqualTo(1500.0);
  }

  @Test
  void tc069_tc072_tc073_tc076_aiRecommendationAndFeedbackValidation() throws Exception {
    User brand = account(Role.BRAND);
    BrandProfile bp = createBrand(brand, "Rec Validation Brand");
    UUID campaignId = createReadyCampaign(brand, bp, "Rec Validation Campaign");

    Creator cObj = createBeautyCreator("rec_val_" + UUID.randomUUID().toString().substring(0, 6), 50_000L, "TIKTOK");
    UUID c1 = cObj.getId();
    call(brand, post("/campaigns/" + campaignId + "/shortlist"), Map.of("creatorId", c1, "priority", "HIGH"), 200);
    jdbc.update(
        "update campaign_embedding_job set status='READY' where context_id in "
            + "(select embedding_source_context_id from campaign_context where campaign_id=?)",
        campaignId);

    // TC-069: Invalid characters in Idempotency-Key -> 400
    call(
        brand,
        post("/campaigns/" + campaignId + "/ai-recommendations?candidateSource=SHORTLIST")
            .header("Idempotency-Key", "bad key with spaces!"),
        Map.of("selectedCreatorIds", List.of(c1)),
        400);

    // TC-072: Duplicate creatorIds -> 400
    call(
        brand,
        post("/campaigns/" + campaignId + "/ai-recommendations?candidateSource=SHORTLIST&creatorIds="
                + c1 + "&creatorIds=" + c1)
            .header("Idempotency-Key", "valid-key-" + UUID.randomUUID()),
        null,
        400);

    // TC-073: More than 100 selected channels -> 400
    StringBuilder over100Query = new StringBuilder("/campaigns/")
        .append(campaignId)
        .append("/ai-recommendations?candidateSource=SHORTLIST");
    for (int i = 0; i < 101; i++) {
      over100Query.append("&creatorIds=").append(UUID.randomUUID());
    }
    call(
        brand,
        post(over100Query.toString())
            .header("Idempotency-Key", "valid-key-" + UUID.randomUUID()),
        null,
        400);

    // TC-076: Feedback without creatorId -> 400
    call(
        brand,
        post("/campaigns/" + campaignId + "/ai-recommendations/feedback"),
        Map.of("action", "REJECT", "reason", "Missing creatorId"),
        400);
  }

  @Test
  void tc096_tc097_tc099_tc100_tc101_tc102_campaignHeadersArchiveDeleteAndAutofill() throws Exception {
    User brand = account(Role.BRAND);
    BrandProfile bp = createBrand(brand, "Campaign Header Brand");

    JsonNode created =
        call(brand, post("/brands/" + bp.getId() + "/campaigns"), validCampaignRequest("Draft One"), 201);
    UUID id = UUID.fromString(created.path("data").path("id").asText());
    long rev = created.path("data").path("campaignRevision").asLong();

    // TC-096: Update without If-Match -> 428 PRECONDITION_REQUIRED (call mvc directly without TestCampaignHttp.revision)
    MvcResult missingHeaderRes =
        mvc.perform(
                put("/campaigns/" + id)
                    .header("Authorization", "Bearer " + jwt.generateToken(brand))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsBytes(validCampaignRequest("No If-Match"))))
            .andExpect(status().is(428))
            .andReturn();
    JsonNode missingHeader = json.readTree(missingHeaderRes.getResponse().getContentAsString());
    assertThat(missingHeader.path("code").asText()).isEqualTo("PRECONDITION_REQUIRED");

    // TC-097: Update with malformed If-Match -> 400
    call(
        brand,
        put("/campaigns/" + id).header("If-Match", "malformed-etag"),
        validCampaignRequest("Bad If-Match"),
        400);

    // TC-099: Archive draft campaign -> ARCHIVED
    JsonNode archived =
        call(
            brand,
            patch("/campaigns/" + id + "/archive")
                .header("If-Match", "\"campaign:" + id + ":r" + rev + "\""),
            null,
            200);
    assertThat(archived.path("data").path("status").asText()).isEqualTo("ARCHIVED");

    // TC-100: Delete unused draft campaign -> 204, then GET -> 404
    JsonNode created2 =
        call(brand, post("/brands/" + bp.getId() + "/campaigns"), validCampaignRequest("Draft Two"), 201);
    UUID id2 = UUID.fromString(created2.path("data").path("id").asText());
    long rev2 = created2.path("data").path("campaignRevision").asLong();
    mvc.perform(
            delete("/campaigns/" + id2)
                .header("Authorization", "Bearer " + jwt.generateToken(brand))
                .header("If-Match", "\"campaign:" + id2 + ":r" + rev2 + "\""))
        .andExpect(status().isNoContent());
    call(brand, get("/campaigns/" + id2), null, 404);

    // TC-101: Autofill prompt below min length (<10) -> 400
    call(brand, post("/ai/campaign-autofill"), Map.of("prompt", "short"), 400);

    // TC-102: Autofill prompt above max length (>1000) -> 400
    call(brand, post("/ai/campaign-autofill"), Map.of("prompt", "x".repeat(1001)), 400);
  }

  @Test
  void tc149_tc150_tc161_crawlFieldsAndCrawlerJobValidation() throws Exception {
    User brand = account(Role.BRAND);
    User manager = account(Role.DATA_MANAGER);

    // TC-150: Brand denied (403); Data Manager allowed (200)
    call(brand, get("/data/crawl-fields"), null, 403);
    call(manager, get("/data/crawl-fields"), null, 200);

    // TC-149: Blank crawl category name -> 400
    call(
        manager,
        post("/data/crawl-fields"),
        Map.of("name", "   ", "seedKeywords", List.of("skincare")),
        400);

    // TC-161: Malformed crawler job UUID -> 400
    call(manager, get("/data/crawler/batch-crawl/jobs/not-a-valid-uuid"), null, 400);
  }

  @Test
  void tc115_tc116_tc133_tc134_tc135_tc136_tc137_tc230_billingSecurityAndIsolation() throws Exception {
    User brandA = account(Role.BRAND);
    BrandProfile bpA = createBrand(brandA, "Billing Brand A");
    User brandB = account(Role.BRAND);
    BrandProfile bpB = createBrand(brandB, "Billing Brand B");
    User creator = account(Role.CREATOR);

    // TC-115: Invalid checkout input -> 400
    call(brandA, post("/billing/subscribe"), Map.of(), 400);

    // TC-116: Unauthorized checkout (Creator role) -> 403
    call(creator, post("/billing/subscribe"), Map.of("planId", UUID.randomUUID()), 403);

    // Seed a plan + pending subscription + payment for Brand A and Brand B
    Subscription subA = grantSubscription(bpA, SubscriptionStatus.PENDING);
    Subscription subB = grantSubscription(bpB, SubscriptionStatus.PENDING);

    String txnA = "TXN_A_" + UUID.randomUUID().toString().substring(0, 8);
    String txnB = "TXN_B_" + UUID.randomUUID().toString().substring(0, 8);
    paymentRepo.saveAndFlush(
        Payment.builder()
            .brandProfile(bpA)
            .subscription(subA)
            .amount(BigDecimal.valueOf(100_000))
            .currency("VND")
            .paymentGateway("VNPAY")
            .transactionCode(txnA)
            .status(PaymentStatus.PENDING)
            .createdAt(LocalDateTime.now())
            .build());
    paymentRepo.saveAndFlush(
        Payment.builder()
            .brandProfile(bpB)
            .subscription(subB)
            .amount(BigDecimal.valueOf(100_000))
            .currency("VND")
            .paymentGateway("VNPAY")
            .transactionCode(txnB)
            .status(PaymentStatus.PENDING)
            .createdAt(LocalDateTime.now())
            .build());

    // TC-133: Validly signed VNPay IPN with mismatched amount (expected 100000*100 = 10000000, send 20000000) -> 200 RspCode=04
    Map<String, String> mismatchParams = new LinkedHashMap<>();
    mismatchParams.put("vnp_TmnCode", vnPayProperties.getTmnCode());
    mismatchParams.put("vnp_TxnRef", txnA);
    mismatchParams.put("vnp_Amount", "20000000");
    mismatchParams.put("vnp_ResponseCode", "00");
    mismatchParams.put("vnp_TransactionStatus", "00");
    mismatchParams.put("vnp_SecureHash", VnPayUtil.hashAllFields(mismatchParams, vnPayProperties.getHashSecret()));

    MvcResult mismatchRes =
        mvc.perform(
                get("/billing/vnpay/ipn")
                    .param("vnp_TmnCode", mismatchParams.get("vnp_TmnCode"))
                    .param("vnp_TxnRef", mismatchParams.get("vnp_TxnRef"))
                    .param("vnp_Amount", mismatchParams.get("vnp_Amount"))
                    .param("vnp_ResponseCode", mismatchParams.get("vnp_ResponseCode"))
                    .param("vnp_TransactionStatus", mismatchParams.get("vnp_TransactionStatus"))
                    .param("vnp_SecureHash", mismatchParams.get("vnp_SecureHash")))
            .andExpect(status().isOk())
            .andReturn();
    JsonNode mismatchJson = json.readTree(mismatchRes.getResponse().getContentAsString());
    assertThat(mismatchJson.path("RspCode").asText()).isEqualTo("04");

    // TC-137: Validly signed VNPay IPN for unknown txnRef -> 200 RspCode=01
    Map<String, String> unknownParams = new LinkedHashMap<>();
    unknownParams.put("vnp_TmnCode", vnPayProperties.getTmnCode());
    unknownParams.put("vnp_TxnRef", "UNKNOWN_" + UUID.randomUUID());
    unknownParams.put("vnp_Amount", "10000000");
    unknownParams.put("vnp_ResponseCode", "00");
    unknownParams.put("vnp_TransactionStatus", "00");
    unknownParams.put("vnp_SecureHash", VnPayUtil.hashAllFields(unknownParams, vnPayProperties.getHashSecret()));

    MvcResult unknownRes =
        mvc.perform(
                get("/billing/vnpay/ipn")
                    .param("vnp_TmnCode", unknownParams.get("vnp_TmnCode"))
                    .param("vnp_TxnRef", unknownParams.get("vnp_TxnRef"))
                    .param("vnp_Amount", unknownParams.get("vnp_Amount"))
                    .param("vnp_ResponseCode", unknownParams.get("vnp_ResponseCode"))
                    .param("vnp_TransactionStatus", unknownParams.get("vnp_TransactionStatus"))
                    .param("vnp_SecureHash", unknownParams.get("vnp_SecureHash")))
            .andExpect(status().isOk())
            .andReturn();
    JsonNode unknownJson = json.readTree(unknownRes.getResponse().getContentAsString());
    assertThat(unknownJson.path("RspCode").asText()).isEqualTo("01");

    // TC-134: Brand B cannot see Brand A's payment reference -> 404
    call(brandB, get("/billing/payments/" + txnA), null, 404);

    // TC-135: Brand A payment history only includes Brand A's transactions
    JsonNode histA = call(brandA, get("/billing/payments?page=0&size=20"), null, 200);
    List<String> refsA = new ArrayList<>();
    histA.path("data").path("items").forEach(n -> refsA.add(n.path("transactionCode").asText()));
    assertThat(refsA).contains(txnA).doesNotContain(txnB);

    // TC-136: Normalize negative page and oversized size
    JsonNode normHist = call(brandA, get("/billing/payments?page=-1&size=500"), null, 200);
    assertThat(normHist.path("data").path("page").asInt()).isEqualTo(0);
    assertThat(normHist.path("data").path("size").asInt()).isEqualTo(100);

    // TC-230: BCrypt password hashing + VNPay HMAC-SHA512 verification
    String rawPw = "StrongPass#2026!";
    String hash = encoder.encode(rawPw);
    assertThat(hash).startsWith("$2");
    assertThat(encoder.matches(rawPw, hash)).isTrue();
    assertThat(encoder.matches("WrongPass#2026!", hash)).isFalse();

    Map<String, String> verifyInput = new LinkedHashMap<>(mismatchParams);
    verifyInput.remove("vnp_SecureHash");
    String validSig = VnPayUtil.hashAllFields(verifyInput, vnPayProperties.getHashSecret());
    assertThat(validSig).hasSize(128);
    assertThat(VnPayUtil.hashAllFields(verifyInput, vnPayProperties.getHashSecret())).isEqualTo(validSig);
    Map<String, String> tamperedMap = new LinkedHashMap<>(verifyInput);
    tamperedMap.put("vnp_Amount", "20000001");
    assertThat(VnPayUtil.hashAllFields(tamperedMap, vnPayProperties.getHashSecret())).isNotEqualTo(validSig);
    assertThat(VnPayUtil.hmacSHA512(vnPayProperties.getHashSecret(), "sample-payload"))
        .isEqualTo(VnPayUtil.hmacSHA512(vnPayProperties.getHashSecret(), "sample-payload"))
        .isNotEqualTo(VnPayUtil.hmacSHA512(vnPayProperties.getHashSecret(), "sample-payload-tampered"));
  }

  @Test
  void tc185_tc186_tc187_tc188_shortlistBatchValidationAndFiltering() throws Exception {
    User brand = account(Role.BRAND);
    BrandProfile bp = createBrand(brand, "Shortlist Batch Brand");
    UUID campaignId = createReadyCampaign(brand, bp, "Shortlist Filter Campaign");

    Creator tt = createBeautyCreator("sl_tt_" + UUID.randomUUID().toString().substring(0, 6), 50_000L, "TIKTOK");
    Creator ig = createBeautyCreator("sl_ig_" + UUID.randomUUID().toString().substring(0, 6), 60_000L, "INSTAGRAM");

    // TC-185: Empty shortlist batch -> 400
    call(brand, post("/campaigns/" + campaignId + "/shortlist/batch"), Map.of("items", List.of()), 400);

    // TC-186: Batch > 100 channels -> 400
    List<Map<String, Object>> over100 = new ArrayList<>();
    for (int i = 0; i < 101; i++) {
      over100.add(Map.of("creatorId", UUID.randomUUID(), "priority", "MEDIUM"));
    }
    call(brand, post("/campaigns/" + campaignId + "/shortlist/batch"), Map.of("items", over100), 400);

    // TC-187: Null entry in shortlist batch -> 400
    mvc.perform(
            post("/campaigns/" + campaignId + "/shortlist/batch")
                .header("Authorization", "Bearer " + jwt.generateToken(brand))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"items\":[null]}"))
        .andExpect(status().isBadRequest());

    // TC-188: Filter shortlist by priority and platform without mutating shortlist
    call(
        brand,
        post("/campaigns/" + campaignId + "/shortlist"),
        Map.of("creatorId", tt.getId(), "priority", "HIGH"),
        200);
    call(
        brand,
        post("/campaigns/" + campaignId + "/shortlist"),
        Map.of("creatorId", ig.getId(), "priority", "LOW"),
        200);

    JsonNode filtered =
        call(brand, get("/campaigns/" + campaignId + "/shortlist?priority=HIGH&platform=TIKTOK"), null, 200);
    assertThat(filtered.path("data").path("content").size()).isEqualTo(1);
    assertThat(filtered.path("data").path("content").get(0).path("creatorId").asText())
        .isEqualTo(tt.getId().toString());

    JsonNode all = call(brand, get("/campaigns/" + campaignId + "/shortlist"), null, 200);
    assertThat(all.path("data").path("content").size()).isEqualTo(2);
  }
}
