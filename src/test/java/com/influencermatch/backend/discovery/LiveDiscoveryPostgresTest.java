package com.influencermatch.backend.discovery;

import static org.assertj.core.api.Assertions.*;
import com.influencermatch.backend.discovery.service.LiveDiscoveryStore;
import com.influencermatch.backend.support.PostgresApiTestSupport;
import com.influencermatch.backend.user.enums.Role;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;

class LiveDiscoveryPostgresTest extends PostgresApiTestSupport {
  @Autowired LiveDiscoveryStore store;

  @Test void duplicateRequestsReuseOneJobAndCompletedSearchCanRunAgain() throws Exception {
    var owner = account(Role.BRAND);
    var brand = createBrand(owner);
    var campaign = createCampaign(owner, brand);
    var first = UUID.randomUUID();
    var reservation = store.reserve(first, campaign, owner.getId(), "{}", "[]", 90);
    assertThat(reservation.created()).isTrue();
    store.dispatched(first, UUID.randomUUID().toString());
    var repeated = store.reserve(UUID.randomUUID(), campaign, owner.getId(), "{}", "[]", 90);
    assertThat(repeated.id()).isEqualTo(first);
    assertThat(repeated.created()).isFalse();
    assertThat(store.get(first, campaign, owner.getId()).get("status")).isEqualTo("QUEUED");
    store.complete(first, "{\"status\":\"COMPLETED\"}", "[]");
    assertThat(store.reserve(UUID.randomUUID(), campaign, owner.getId(), "{}", "[]", 90).created()).isTrue();
  }

  @Test void autoHidePreservesCreatorAndAuditsOnceWithoutChargingBrandQuota() throws Exception {
    var owner = account(Role.BRAND);
    var brand = createBrand(owner);
    grantCampaignSubscription(brand, 100);
    var creator = UUID.randomUUID();
    jdbc.update("INSERT INTO creator(id,platform,external_id,user_name,created_at,updated_at) "
        + "VALUES(?,'TIKTOK',?,?,now(),now())", creator, creator.toString(), "live-" + creator);
    store.hideInactive(creator, owner.getId(), 90);
    store.hideInactive(creator, owner.getId(), 90);
    assertThat(jdbc.queryForObject("SELECT discovery_hidden FROM creator WHERE id=?", Boolean.class, creator)).isTrue();
    assertThat(jdbc.queryForObject("SELECT count(*) FROM creator_visibility_audit WHERE creator_id=?", Integer.class, creator)).isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT used_refresh_quota FROM subscription WHERE brand_profile_id=?", Integer.class, brand)).isZero();
  }
}
