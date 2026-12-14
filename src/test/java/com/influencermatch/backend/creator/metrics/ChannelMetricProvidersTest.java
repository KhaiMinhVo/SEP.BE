package com.influencermatch.backend.creator.metrics;

import static com.influencermatch.backend.creator.metrics.ChannelMetricResult.Status.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import com.influencermatch.backend.creator.meta.*;
import com.influencermatch.backend.creator.tiktok.*;
import java.net.SocketTimeoutException;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class ChannelMetricProvidersTest {
  private static final String FB = "https://graph.facebook.com/v26.0";
  private static final String IG = "https://graph.instagram.com/v26.0";
  private static final String TT = "https://open.tiktokapis.com/v2";
  private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
  private ChannelMetricProviders providers;
  private MockRestServiceServer http;

  @BeforeEach
  void setUp() {
    var builder = RestClient.builder();
    http = MockRestServiceServer.bindTo(builder).build();
    providers = new ChannelMetricProviders(
        new MetaOAuthProperties(true, "1", "unused", null, "v26.0", "", ""),
        new InstagramOAuthProperties(true, "1", "unused", "v26.0", "", ""),
        new TikTokLoginProperties(true, "app", "unused", "", ""),
        new TikTokOAuthSettings(TikTokOAuthSettings.Mode.SANDBOX, null),
        new InstagramUnifiedOAuthProperties(true, "2", "unused", "456", "v26.0", "", ""), builder.build());
    for (String flag : List.of("facebookEnabled", "facebookInsights", "instagramEnabled",
        "instagramInsights", "tiktokEnabled", "tiktokVideo")) {
      ReflectionTestUtils.setField(providers, flag, true);
    }
  }

  @Test
  void facebookReturnsFollowerCountWhenInsightsPermissionIsMissing() {
    respond(FB + "/111", "{\"followers_count\":28}");
    var result = providers.collect(facebookGrant(false));
    assertThat(result.followers().number()).isEqualByComparingTo("28");
    assertThat(result.views().status()).isEqualTo(PERMISSION_REQUIRED);
    http.verify();
  }

  @Test
  void facebookConfirmsZeroOnlyAfterCheckingBothCollections() {
    respond(FB + "/111/video_reels", "{\"data\":[]}");
    respond(FB + "/111/published_posts", "{\"data\":[]}");
    assertThat(providers.hasNoVideos(facebookGrant(true))).isTrue();
    http.verify();
  }

  @Test
  void instagramWithMoreMediaPagesCannotConfirmZeroFromTheFirstPage() {
    var grant = new MetricGrant("INSTAGRAM", "999", "ig-token", null,
        Set.of("instagram_business_manage_insights"), NOW.plusSeconds(3600), null, false, true);
    respond(IG + "/999/media", """
        {"data":[{"media_type":"IMAGE"}],"paging":{"next":"https://graph.instagram.com/next"}}
        """);
    respond(IG + "/999/media", "{\"data\":[{\"media_type\":\"IMAGE\"}]}");
    assertThat(providers.hasNoVideos(grant)).isFalse();
    assertThat(providers.hasNoVideos(grant)).isTrue();
    http.verify();
  }

  @Test
  void facebookUsesPageTokenAndPreservesFollowersOnVideoTimeout() {
    respond(FB + "/111", "{\"followers_count\":8}");
    http.expect(request -> assertThat(request.getURI().getPath()).endsWith("/111/video_reels"))
        .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer page-token"))
        .andRespond(withException(new SocketTimeoutException()));
    respond(FB + "/111/published_posts", "{\"data\":[]}");
    var result = providers.collect(facebookGrant(true));
    assertThat(result.followers().number()).isEqualByComparingTo("8");
    assertThat(result.views().status()).isEqualTo(FAILED);
    http.verify();
  }

  @Test
  void facebookUsesTheVideoAndReelMetricsForTheirOwnContentTypes() {
    respond(FB + "/111", "{\"followers_count\":8}");
    respond(FB + "/111/video_reels", "{\"data\":[{\"id\":\"8\",\"updated_time\":\"2026-11-05T10:00:00+0000\"}]}");
    respond(FB + "/111/published_posts", """
        {"data":[{"created_time":"2026-11-04T10:00:00+0000",
          "attachments":{"data":[{"media_type":"video","target":{"id":"7"}}]}}]}
        """);
    http.expect(request -> assertThat(request.getURI().getPath()).endsWith("/8/video_insights"))
        .andExpect(queryParam("metric", "fb_reels_total_plays"))
        .andRespond(withSuccess("{\"data\":[{\"name\":\"fb_reels_total_plays\",\"values\":[{\"value\":10}]}]}",
            MediaType.APPLICATION_JSON));
    http.expect(request -> assertThat(request.getURI().getPath()).endsWith("/7/video_insights"))
        .andExpect(queryParam("metric", "total_video_views"))
        .andRespond(withSuccess("{\"data\":[{\"name\":\"total_video_views\",\"values\":[{\"value\":20}]}]}",
            MediaType.APPLICATION_JSON));
    assertThat(providers.collect(facebookGrant(true)).views().number()).isEqualByComparingTo("15");
    http.verify();
  }

  @Test
  void instagramExcludesPhotosAndMissingViewCountsButCountsRealZero() {
    respond(IG + "/999", "{\"followers_count\":0}");
    respond(IG + "/999/media", """
        {"data":[{"id":"100","media_type":"IMAGE"},{"id":"200","media_type":"VIDEO"},
                 {"id":"300","media_type":"VIDEO"},{"id":"400","media_type":"VIDEO"}]}
        """);
    respond(IG + "/200/insights", "{\"data\":[{\"name\":\"views\",\"values\":[{\"value\":0}]}]}");
    respond(IG + "/300/insights", "{\"data\":[]}");
    respond(IG + "/400/insights", "{\"data\":[{\"name\":\"views\",\"values\":[{\"value\":31}]}]}");
    var result = providers.collect(new MetricGrant("INSTAGRAM", "999", "ig-token", null,
        Set.of("instagram_business_manage_insights"), NOW.plusSeconds(3600), null, false, true));
    assertThat(result.followers().number()).isEqualByComparingTo("0");
    assertThat(result.views().number()).isEqualByComparingTo("15.50");
    assertThat(result.sampleSize()).isEqualTo(2);
    http.verify();
  }

  @Test
  void unifiedInstagramReadsInsightsDirectlyWithItsSystemUserToken() {
    var proof = new MetaDtos.Proof("business:system-user", "system-token", NOW.plusSeconds(600),
        Set.of("instagram_basic", "instagram_manage_insights"),
        List.of(new MetaDtos.Asset("999", null, "Creator", "creator")), NOW.plusSeconds(86400));
    var grant = providers.metaGrant("INSTAGRAM", OAuthFlow.INSTAGRAM_UNIFIED_LOGIN, "999", proof);
    assertThat(grant.upgrade()).isFalse();
    assertThat(grant.expiresAt()).isEqualTo(NOW.plusSeconds(86400));

    http.expect(request -> assertThat(request.getURI().getPath()).endsWith("/999"))
        .andExpect(queryParam("fields", "followers_count"))
        .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer system-token"))
        .andRespond(withSuccess("{\"followers_count\":50}", MediaType.APPLICATION_JSON));
    respond(FB + "/999/media", "{\"data\":[{\"id\":\"200\",\"media_type\":\"VIDEO\"}]}");
    respond(FB + "/200/insights", "{\"data\":[{\"name\":\"views\",\"values\":[{\"value\":24}]}]}");
    var result = providers.collect(providers.renew(grant, NOW.plusSeconds(601)));
    assertThat(result.followers().number()).isEqualByComparingTo("50");
    assertThat(result.views().number()).isEqualByComparingTo("24");
    assertThat(result.sampleSize()).isEqualTo(1);
    assertThatThrownBy(() -> providers.renew(grant, NOW.plusSeconds(86400)))
        .isInstanceOf(ChannelMetricProviders.ReauthorizationRequired.class);
    http.verify();
  }

  @Test
  void tiktokRequestsFivePublicVideosForTheVerifiedAccount() {
    respond(TT + "/user/info/", """
        {"data":{"user":{"open_id":"open-id","follower_count":13}},"error":{"code":"ok"}}
        """);
    http.expect(request -> assertThat(request.getURI().toString()).startsWith(TT + "/video/list/"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(content().json("{\"max_count\":5}"))
        .andRespond(withSuccess("""
            {"data":{"videos":[{"id":"10","view_count":10},{"id":"20","view_count":30},
              {"id":"20","view_count":100},{"id":"30"}]},"error":{"code":"ok"}}
            """, MediaType.APPLICATION_JSON));
    var result = providers.collect(tiktokGrant(NOW.plusSeconds(400)));
    assertThat(result.followers().number()).isEqualByComparingTo("13");
    assertThat(result.views().number()).isEqualByComparingTo("20");
    assertThat(result.sampleSize()).isEqualTo(2);
    http.verify();
  }

  @Test
  void tiktokPersistsRotatedTokenAndUsesProviderExpiry() {
    var old = tiktokGrant(NOW.minusSeconds(1));
    http.expect(requestTo(TT + "/oauth/token/"))
        .andExpect(method(HttpMethod.POST))
        .andRespond(withSuccess("""
            {"access_token":"new-token","open_id":"open-id","expires_in":7200,
              "refresh_token":"new-refresh","refresh_expires_in":15552000,
              "scope":"user.info.stats,video.list"}
            """, MediaType.APPLICATION_JSON));
    var rotated = providers.renew(old, NOW);
    assertThat(rotated.refreshToken()).isEqualTo("new-refresh");
    assertThat(rotated.expiresAt()).isEqualTo(NOW.plusSeconds(7200));
    http.verify();
  }

  @Test
  void instagramRenewsItsLongLivedCredentialBeforeExpiry() {
    var grant = new MetricGrant("INSTAGRAM", "999", "old-token", null,
        Set.of("instagram_business_basic"), NOW.plusSeconds(3600), null, false, false);
    http.expect(request -> assertThat(request.getURI().getPath()).isEqualTo("/refresh_access_token"))
        .andExpect(queryParam("grant_type", "ig_refresh_token"))
        .andRespond(withSuccess("{\"access_token\":\"new-token\",\"expires_in\":80000}", MediaType.APPLICATION_JSON));
    var renewed = providers.renew(grant, NOW);
    assertThat(renewed.token()).isEqualTo("new-token");
    assertThat(renewed.expiresAt()).isEqualTo(NOW.plusSeconds(80000));
    http.verify();
  }

  @Test
  void facebookStoresThePageTokenAfterExchangingTheUserToken() {
    var grant = new MetricGrant("FACEBOOK", "111", "short-user-token", null,
        Set.of("pages_read_engagement"), NOW.plusSeconds(3600), null, true, false);
    respond(FB + "/oauth/access_token", "{\"access_token\":\"long-user-token\"}");
    http.expect(request -> assertThat(request.getURI().getPath()).endsWith("/111"))
        .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer long-user-token"))
        .andRespond(withSuccess("{\"id\":\"111\",\"access_token\":\"page-token\"}", MediaType.APPLICATION_JSON));
    respond(FB + "/debug_token", "{\"data\":{\"is_valid\":true,\"expires_at\":0}}");
    var renewed = providers.renew(grant, NOW);
    assertThat(renewed.token()).isEqualTo("page-token");
    assertThat(renewed.upgrade()).isFalse();
    http.verify();
  }

  @Test
  void facebookReusesOnlyTheExpectedPageAsset() {
    var proof = new MetaDtos.Proof("person", "short-token", NOW.plusSeconds(600),
        Set.of("pages_read_engagement"), List.of(new MetaDtos.Asset("222", "222", "Other", "other")));
    assertThatThrownBy(() -> providers.metaGrant("FACEBOOK", OAuthFlow.FACEBOOK_LOGIN, "111", proof))
        .isInstanceOf(NoSuchElementException.class);
  }

  private MetricGrant facebookGrant(boolean insights) {
    return new MetricGrant("FACEBOOK", "111", "page-token", null, Set.of(), null, null, false, insights);
  }

  private MetricGrant tiktokGrant(Instant expires) {
    return new MetricGrant("TIKTOK", "open-id", "old-token", "old-refresh",
        Set.of("user.info.stats", "video.list"), expires, NOW.plusSeconds(6000), false, true);
  }

  private void respond(String endpoint, String json) {
    http.expect(request -> assertThat(request.getURI().toString()).startsWith(endpoint))
        .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
  }

}
