package com.influencermatch.backend.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.influencermatch.backend.config.VnPayConfig;
import com.influencermatch.backend.billing.utils.VnPayUtil;
import com.influencermatch.backend.support.PostgresApiTestSupport;
import com.influencermatch.backend.user.enums.Role;
import com.influencermatch.backend.user.model.User;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Real application/database/signature checks; no provider response is mocked as payment evidence. */
class NgocBillingRegressionPostgresTest extends PostgresApiTestSupport {
  @Autowired VnPayConfig vnPay;
  record Fixture(User owner, UUID brand, UUID plan, String ref) {}

  Fixture checkout() throws Exception {
    var admin = account(Role.ADMIN);
    var owner = account(Role.BRAND);
    var brand = createBrand(owner);
    UUID plan = UUID.fromString(call(admin, post("/plans"), Map.of(
        "planName", "Ngoc-" + UUID.randomUUID(), "price", 10000, "currency", "VND",
        "durationDays", 30, "campaignQuota", 3, "recommendationQuota", 5, "refreshQuota", 2), 201)
        .path("data").path("id").asText());
    String ref = call(owner, post("/billing/subscribe"), Map.of("planId", plan), 200)
        .path("data").path("transactionCode").asText();
    return new Fixture(owner, brand, plan, ref);
  }

  void callback(String ref, String amount, String response, String transaction, String expected) throws Exception {
    Map<String, String> fields = new HashMap<>();
    fields.put("vnp_TmnCode", vnPay.getTmnCode()); fields.put("vnp_TxnRef", ref);
    fields.put("vnp_Amount", amount); fields.put("vnp_ResponseCode", response);
    fields.put("vnp_TransactionStatus", transaction);
    fields.put("vnp_SecureHash", VnPayUtil.hashAllFields(fields, vnPay.getHashSecret()));
    var request = get("/billing/vnpay/ipn"); fields.forEach(request::param);
    mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.RspCode").value(expected));
  }

  List<String> subscriptions(UUID brand) {
    return jdbc.queryForList("select to_jsonb(s)::text from subscription s where brand_profile_id=? order by id",
        String.class, brand);
  }

  @Test void verifiedCallbackSettlesOnceAndReplayPreservesEveryEntitlement() throws Exception {
    var f = checkout();
    assertThat(jdbc.queryForObject("select status from payment where transaction_code=?", String.class, f.ref())).isEqualTo("PENDING");
    callback(f.ref(), "1000000", "00", "00", "00");
    assertThat(jdbc.queryForObject("select status from payment where transaction_code=?", String.class, f.ref())).isEqualTo("PAID");
    assertThat(jdbc.queryForObject("select count(*) from subscription where brand_profile_id=? and status='ACTIVE'", Integer.class, f.brand())).isEqualTo(1);
    var before = subscriptions(f.brand());
    callback(f.ref(), "1000000", "00", "00", "00");
    assertThat(subscriptions(f.brand())).containsExactlyElementsOf(before);
    assertThat(jdbc.queryForObject("select count(*) from payment where transaction_code=?", Integer.class, f.ref())).isEqualTo(1);
  }

  @Test void signedWrongAmountAndUnknownReferenceNeverSettleOrChangeSubscription() throws Exception {
    var f = checkout(); var before = subscriptions(f.brand());
    callback(f.ref(), "1000001", "00", "00", "04");
    assertThat(subscriptions(f.brand())).containsExactlyElementsOf(before);
    assertThat(jdbc.queryForObject("select status from payment where transaction_code=?", String.class, f.ref())).isEqualTo("PENDING");
    callback("missing-" + UUID.randomUUID(), "1000000", "00", "00", "01");
    assertThat(subscriptions(f.brand())).containsExactlyElementsOf(before);
  }

  @Test void failedUpgradeLeavesThePriorActiveSubscriptionUnchanged() throws Exception {
    var f = checkout();
    var admin = account(Role.ADMIN);
    UUID prior = UUID.fromString(call(admin, post("/admin/subscriptions"),
        Map.of("brandId", f.brand(), "planId", f.plan()), 200).path("data").path("id").asText());
    String before = jdbc.queryForObject("select to_jsonb(s)::text from subscription s where id=?", String.class, prior);
    assertThat(jdbc.queryForObject("select status from subscription where id=?", String.class, prior)).isEqualTo("ACTIVE");
    callback(f.ref(), "1000000", "24", "02", "00");
    assertThat(jdbc.queryForObject("select status from payment where transaction_code=?", String.class, f.ref())).isEqualTo("FAILED");
    assertThat(jdbc.queryForObject("select to_jsonb(s)::text from subscription s where id=?", String.class, prior)).isEqualTo(before);
    assertThat(jdbc.queryForObject("select count(*) from subscription where brand_profile_id=? and status='ACTIVE'", Integer.class, f.brand())).isEqualTo(1);
  }

  @Test void twoBrandPaymentHistoriesAndDetailsAreIsolatedAndPaginationIsClamped() throws Exception {
    var a = checkout(); var b = checkout();
    var own = call(a.owner(), get("/billing/payments/" + a.ref()), null, 200).path("data");
    call(b.owner(), get("/billing/payments/" + a.ref()), null, 404);
    var aRows = call(a.owner(), get("/billing/payments").param("size", "100"), null, 200).path("data").path("items");
    var bRows = call(b.owner(), get("/billing/payments").param("size", "100"), null, 200).path("data").path("items");
    assertThat(aRows).hasSize(1); assertThat(bRows).hasSize(1);
    assertThat(aRows.get(0).path("transactionCode").asText()).isEqualTo(a.ref());
    assertThat(bRows.get(0).path("transactionCode").asText()).isEqualTo(b.ref());
    assertThat(own.path("transactionCode").asText()).isEqualTo(a.ref());
    for (var entry : Map.of("0", 1, "101", 100).entrySet()) {
      var page = call(a.owner(), get("/billing/payments").param("page", "-1").param("size", entry.getKey()), null, 200).path("data");
      assertThat(page.path("page").asInt()).isZero(); assertThat(page.path("size").asInt()).isEqualTo(entry.getValue());
    }
  }
}
