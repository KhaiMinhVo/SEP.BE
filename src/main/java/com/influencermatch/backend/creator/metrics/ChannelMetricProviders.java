package com.influencermatch.backend.creator.metrics;

import static com.influencermatch.backend.creator.metrics.ChannelMetricResult.Status.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.influencermatch.backend.creator.client.provider.TikTokSandboxProofProvider;
import com.influencermatch.backend.creator.meta.*;
import com.influencermatch.backend.creator.tiktok.TikTokLoginProperties;
import com.influencermatch.backend.creator.tiktok.TikTokOAuthSettings;
import com.influencermatch.backend.exception.ForbiddenException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

@Component
@RequiredArgsConstructor
class ChannelMetricProviders {
  private static final int SAMPLE_LIMIT = 5;
  private static final String TIKTOK_API = "https://open.tiktokapis.com/v2";
  private final MetaOAuthProperties facebook;
  private final InstagramOAuthProperties instagram;
  private final TikTokLoginProperties tiktok;
  private final TikTokOAuthSettings tiktokSettings;
  private final InstagramUnifiedOAuthProperties unified;
  private final RestClient http;

  @org.springframework.beans.factory.annotation.Autowired
  ChannelMetricProviders(MetaOAuthProperties facebook, InstagramOAuthProperties instagram,
      TikTokLoginProperties tiktok, TikTokOAuthSettings tiktokSettings,
      InstagramUnifiedOAuthProperties unified) {
    this(facebook, instagram, tiktok, tiktokSettings, unified, client());
  }

  @Value("${application.channel-metrics.facebook:false}")
  private boolean facebookEnabled;

  @Value("${application.channel-metrics.facebook-insights:false}")
  private boolean facebookInsights;

  @Value("${application.channel-metrics.facebook-config-id:}")
  private String facebookConfigId;

  @Value("${application.channel-metrics.instagram-facebook-config-id:}")
  private String instagramFacebookConfigId;

  @Value("${application.channel-metrics.instagram-unified-config-id:}")
  private String instagramUnifiedConfigId;

  @Value("${application.channel-metrics.instagram:false}")
  private boolean instagramEnabled;

  @Value("${application.channel-metrics.instagram-insights:false}")
  private boolean instagramInsights;

  @Value("${application.channel-metrics.tiktok:false}")
  private boolean tiktokEnabled;

  @Value("${application.channel-metrics.tiktok-video:false}")
  private boolean tiktokVideo;

  boolean enabled(String platform, boolean crawlerEnabled) {
    return switch (platform) {
      case "FACEBOOK" -> facebookEnabled && facebook.enabled();
      case "INSTAGRAM" -> instagramEnabled
          && (instagram.enabled() || facebook.enabled() || unified != null && unified.enabled());
      case "TIKTOK" -> tiktokEnabled && (crawlerEnabled || (tiktokSettings.sandbox() && tiktok.enabled()));
      default -> false;
    };
  }

  String consentForLink(String original, String platform, OAuthFlow flow, boolean crawlerViews) {
    if (!enabled(platform, crawlerViews)) return original;
    var builder = UriComponentsBuilder.fromUriString(original);
    if (flow == OAuthFlow.INSTAGRAM_LOGIN) {
      if (crawlerViews || !instagramInsights) return original;
      return builder.replaceQueryParam("scope", "instagram_business_basic,instagram_business_manage_insights")
          .build().toUriString();
    }
    var id = flow == OAuthFlow.INSTAGRAM_UNIFIED_LOGIN ? instagramUnifiedConfigId
        : "INSTAGRAM".equals(platform) ? instagramFacebookConfigId : facebookConfigId;
    if (id != null && id.matches("[0-9]+"))
      return builder.replaceQueryParam("config_id", id).replaceQueryParam("scope").build().toUriString();
    if (builder.build().getQueryParams().containsKey("config_id")) return original;
    if ("FACEBOOK".equals(platform)) {
      String scope = "pages_show_list,pages_read_engagement";
      if (!crawlerViews && facebookInsights) scope += ",read_insights,pages_manage_engagement";
      return builder.replaceQueryParam("scope", scope).build().toUriString();
    }
    return original;
  }

  String tiktokConsentForLink(String original) {
    String scope = "user.info.basic,user.info.profile,user.info.stats";
    if (tiktokVideo) scope += ",video.list";
    return UriComponentsBuilder.fromUriString(original).replaceQueryParam("scope", scope)
        .build().toUriString();
  }

  MetricGrant metaGrant(String platform, OAuthFlow flow, String accountId, MetaDtos.Proof proof) {
    var asset = proof.assets().stream().filter(item -> accountId.equals(item.id())).findFirst().orElseThrow();
    boolean direct = flow == OAuthFlow.INSTAGRAM_LOGIN;
    Set<String> scopes = proof.scopes();
    if ("FACEBOOK".equals(platform)) {
      if (!scopes.contains("pages_read_engagement")) return null;
      boolean insights = scopes.containsAll(Set.of("read_insights", "pages_manage_engagement"))
          && !Collections.disjoint(asset.tasks(), Set.of("ANALYZE", "PROFILE_PLUS_ANALYZE"));
      return new MetricGrant("FACEBOOK", accountId, proof.token(), null, scopes,
          proof.tokenExpiresAt(), null, true, insights);
    }
    if (!scopes.contains(direct ? "instagram_business_basic" : "instagram_basic")) return null;
    boolean unifiedLogin = flow == OAuthFlow.INSTAGRAM_UNIFIED_LOGIN;
    return new MetricGrant(direct ? "INSTAGRAM" : unifiedLogin
        ? "INSTAGRAM_UNIFIED" : "INSTAGRAM_META", direct ? proof.subject() : accountId,
        proof.token(), null, scopes, unifiedLogin ? proof.credentialExpiresAt() : proof.tokenExpiresAt(),
        null, !unifiedLogin,
        scopes.contains(direct ? "instagram_business_manage_insights" : "instagram_manage_insights"));
  }

  MetricGrant tiktokGrant(TikTokSandboxProofProvider.Authorization proof, Instant now) {
    if (Collections.disjoint(proof.scopes(), Set.of("user.info.stats", "video.list"))
        || proof.refreshToken() == null || proof.refreshToken().isBlank()
        || proof.expiresIn() <= 0 || proof.refreshExpiresIn() <= 0) return null;
    return new MetricGrant("TIKTOK", proof.account().openId(), proof.token(), proof.refreshToken(),
        proof.scopes(), now.plusSeconds(proof.expiresIn()), now.plusSeconds(proof.refreshExpiresIn()),
        false, proof.scopes().contains("video.list"));
  }

  MetricGrant renew(MetricGrant grant, Instant now) {
    try {
      if (grant.upgrade()) {
        // Grants queued by older builds did not persist the system user's actual expiry.
        if ("INSTAGRAM_UNIFIED".equals(grant.mode())) throw new ReauthorizationRequired();
        if (!grant.expiresAt().isAfter(now)) throw new ReauthorizationRequired();
        return upgrade(grant, now);
      }
      if ("TIKTOK".equals(grant.mode())) {
        if (grant.expiresAt().isAfter(now.plusSeconds(120))) return grant;
        if (!grant.refreshExpiresAt().isAfter(now)) throw new ReauthorizationRequired();
        var form = new org.springframework.util.LinkedMultiValueMap<String, String>();
        form.add("client_key", tiktok.clientKey());
        form.add("client_secret", tiktok.clientSecret());
        form.add("grant_type", "refresh_token");
        form.add("refresh_token", grant.refreshToken());
        var response = http.post().uri(TIKTOK_API + "/oauth/token/")
            .contentType(org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED)
            .body(form).retrieve().body(JsonNode.class);
        if (response == null) throw new IllegalStateException("Empty TikTok token response");
        String error = response.path("error").asText("");
        if ("invalid_grant".equals(error)) throw new ReauthorizationRequired();
        if (!error.isBlank()) throw new IllegalStateException("TikTok token renewal failed");
        if (!grant.subject().equals(response.path("open_id").asText())) throw new ReauthorizationRequired();
        String refresh = response.path("refresh_token").asText("");
        long refreshTtl = response.path("refresh_expires_in").asLong();
        if (refresh.isBlank() || refreshTtl <= 0) throw new IllegalStateException("Incomplete TikTok token rotation");
        var scopes = response.path("scope").asText("").isBlank() ? grant.scopes()
            : Set.copyOf(Arrays.asList(response.path("scope").asText().split(",")));
        return token(grant, response, now, refresh, now.plusSeconds(refreshTtl), scopes);
      }
      if (grant.expiresAt() == null) return grant; // Graph credential with no advertised expiry.
      if (!grant.expiresAt().isAfter(now)) throw new ReauthorizationRequired();
      if ("INSTAGRAM".equals(grant.mode()) && grant.expiresAt().isBefore(now.plus(Duration.ofDays(7)))) {
        var response = get("https://graph.instagram.com/refresh_access_token", grant.token(),
            Map.of("grant_type", "ig_refresh_token", "access_token", grant.token()));
        return token(grant, response, now, null, null, grant.scopes());
      }
      return grant;
    } catch (RestClientResponseException error) {
      JsonNode body = null;
      try {
        body = error.getResponseBodyAs(JsonNode.class);
      } catch (RuntimeException ignored) {
        // Provider response bodies are never propagated.
      }
      if (status(error) == PERMISSION_REQUIRED || body != null
          && "invalid_grant".equals(body.path("error").asText())) throw new ReauthorizationRequired();
      throw new IllegalStateException("Provider token renewal is temporarily unavailable");
    }
  }

  private MetricGrant upgrade(MetricGrant grant, Instant now) {
    if ("INSTAGRAM".equals(grant.mode())) {
      var response = get("https://graph.instagram.com/access_token", grant.token(), Map.of(
          "grant_type", "ig_exchange_token", "client_secret", instagram.appSecret(), "access_token", grant.token()));
      return token(grant, response, now, null, null, grant.scopes());
    }
    String app = facebook.appId();
    String secret = facebook.appSecret();
    String base = graphBase(grant.mode());
    var response = get(base + "oauth/access_token", grant.token(), Map.of("grant_type", "fb_exchange_token",
        "client_id", app, "client_secret", secret, "fb_exchange_token", grant.token()));
    if (!"FACEBOOK".equals(grant.mode())) return token(grant, response, now, null, null, grant.scopes());
    String userToken = accessToken(response);
    var page = get(base + grant.subject(), userToken, Map.of("fields", "id,access_token"));
    if (!grant.subject().equals(page.path("id").asText())) throw new ReauthorizationRequired();
    String pageToken = accessToken(page);
    var debug = get(base + "debug_token", app + "|" + secret, Map.of("input_token", pageToken)).path("data");
    if (!debug.path("is_valid").asBoolean()) throw new ReauthorizationRequired();
    long expires = debug.path("expires_at").asLong();
    long dataExpires = debug.path("data_access_expires_at").asLong();
    if (dataExpires > 0 && (expires == 0 || dataExpires < expires)) expires = dataExpires;
    return new MetricGrant(grant.mode(), grant.subject(), pageToken, null, grant.scopes(),
        expires == 0 ? null : Instant.ofEpochSecond(expires), null, false, grant.insights());
  }

  private MetricGrant token(MetricGrant grant, JsonNode response, Instant now, String refresh,
      Instant refreshExpiry, Set<String> scopes) {
    long ttl = response.path("expires_in").asLong();
    if (ttl <= 0) throw new IllegalStateException("Provider did not return token expiry");
    return new MetricGrant(grant.mode(), grant.subject(), accessToken(response), refresh,
        scopes, now.plusSeconds(ttl), refreshExpiry, false, grant.insights());
  }

  private String accessToken(JsonNode response) {
    String value = response.path("access_token").asText("");
    if (value.isBlank()) throw new ReauthorizationRequired();
    return value;
  }

  private String graphBase(String mode) {
    if ("INSTAGRAM".equals(mode)) return "https://graph.instagram.com/" + instagram.graphApiVersion() + "/";
    String version = "INSTAGRAM_UNIFIED".equals(mode) ? unified.graphApiVersion() : facebook.graphApiVersion();
    return "https://graph.facebook.com/" + version + "/";
  }

  ChannelMetricResult collect(MetricGrant grant) {
    return switch (grant.mode()) {
      case "TIKTOK" -> tiktokStats(grant.subject(), grant.token(), grant.scopes());
      case "FACEBOOK" -> {
        String base = graphBase(grant.mode());
        var followers = followers(grant);
        yield facebookInsights && grant.insights()
            ? facebookViews(base, grant.subject(), grant.token(), followers)
            : new ChannelMetricResult(followers, ChannelMetricResult.Value.unavailable(PERMISSION_REQUIRED), null);
      }
      default -> instagramStats(graphBase(grant.mode()), grant.subject(), grant.token(), grant.insights(),
          followers(grant));
    };
  }

  ChannelMetricResult.Value followers(MetricGrant grant) {
    return metric(() -> get(graphBase(grant.mode()) + grant.subject(), grant.token(),
        Map.of("fields", "followers_count")).path("followers_count"));
  }

  boolean hasNoVideos(MetricGrant grant) {
    if (!grant.insights() || "TIKTOK".equals(grant.mode())) return false;
    String subject = graphBase(grant.mode()) + grant.subject();
    try {
      if ("FACEBOOK".equals(grant.mode())) {
        return facebookInsights
            && emptyCollection(get(subject + "/video_reels", grant.token(), Map.of("limit", "1")))
            && emptyCollection(get(subject + "/published_posts", grant.token(), Map.of("limit", "1")));
      }
      if (!instagramInsights) return false;
      var media = get(subject + "/media", grant.token(), Map.of("fields", "media_type", "limit", "25"));
      if (media.hasNonNull("error") || !lastPage(media)) return false;
      for (JsonNode item : graphItems(media)) {
        if (!"IMAGE".equals(item.path("media_type").asText())) return false;
      }
      return true;
    } catch (RuntimeException unavailable) {
      // Permission failures and incomplete responses do not confirm a video count.
      return false;
    }
  }

  private boolean emptyCollection(JsonNode response) {
    return !response.hasNonNull("error") && lastPage(response) && graphItems(response).isEmpty();
  }

  private boolean lastPage(JsonNode response) {
    var paging = response.path("paging");
    if (paging.isMissingNode() || paging.isNull()) return true;
    if (!paging.isObject()) return false;
    var next = paging.path("next");
    return next.isMissingNode() || next.isNull() || (next.isTextual() && next.asText().isBlank());
  }

  static final class ReauthorizationRequired extends RuntimeException {}

  private record FacebookVideo(String id, Instant publishedAt, String metric) {}

  private ChannelMetricResult facebookViews(
      String base, String pageId, String token, ChannelMetricResult.Value followers) {
    var media = new LinkedHashMap<String, FacebookVideo>();
    var sample = new ArrayList<ChannelMetricResult.Value>();
    try {
      var result = get(base + pageId + "/video_reels", token, Map.of("limit", "5"));
      for (JsonNode reel : graphItems(result)) {
        String id = reel.path("id").asText("");
        if (id.matches("[0-9]+")) media.putIfAbsent(id, new FacebookVideo(id,
            time(reel.path("created_time").asText(reel.path("updated_time").asText())), "fb_reels_total_plays"));
      }
    } catch (RestClientResponseException error) {
      sample.add(ChannelMetricResult.Value.unavailable(status(error)));
    } catch (RuntimeException error) {
      sample.add(ChannelMetricResult.Value.unavailable(FAILED));
    }
    try {
      var params = new HashMap<>(Map.of("fields",
          "created_time,from{id},status_type,attachments{media_type,target{id}}", "limit", "25"));
      Set<String> cursors = new HashSet<>();
      int videos = 0;
      for (int index = 0; index < 3 && videos < SAMPLE_LIMIT; index++) {
        var posts = get(base + pageId + "/published_posts", token, params);
        for (JsonNode post : graphItems(posts)) {
          String author = post.path("from").path("id").asText(pageId);
          if (!pageId.equals(author) || "shared_story".equals(post.path("status_type").asText())) continue;
          for (JsonNode attachment : post.path("attachments").path("data")) {
            if (!"video".equals(attachment.path("media_type").asText())) continue;
            String id = attachment.path("target").path("id").asText("");
            if (!id.matches("[0-9]+") || media.containsKey(id)) continue;
            media.put(id, new FacebookVideo(id, time(post.path("created_time").asText()), "total_video_views"));
            videos++;
          }
        }
        if (!nextPage(posts, params, cursors)) break;
      }
    } catch (RestClientResponseException error) {
      sample.add(ChannelMetricResult.Value.unavailable(status(error)));
    } catch (RuntimeException error) {
      sample.add(ChannelMetricResult.Value.unavailable(FAILED));
    }
    media.values().stream().sorted(Comparator.comparing(FacebookVideo::publishedAt).reversed())
        .limit(SAMPLE_LIMIT).forEach(video -> sample.add(metric(() -> insight(
            get(base + video.id() + "/video_insights", token, Map.of("metric", video.metric())), video.metric()))));
    return ChannelMetricResult.aggregate(followers, sample);
  }

  private Instant time(String value) {
    try {
      if (value.matches("[0-9]{1,10}")) return Instant.ofEpochSecond(Long.parseLong(value));
      return OffsetDateTime.parse(value.replaceFirst("([+-][0-9]{2})([0-9]{2})$", "$1:$2")).toInstant();
    } catch (DateTimeParseException error) {
      return Instant.EPOCH;
    }
  }

  private ChannelMetricResult instagramStats(String base, String subject, String token, boolean insightsAllowed,
      ChannelMetricResult.Value followers) {
    if (!instagramInsights || !insightsAllowed)
      return new ChannelMetricResult(followers, ChannelMetricResult.Value.unavailable(PERMISSION_REQUIRED), null);
    try {
      var ids = recentInstagramVideos(base + subject + "/media", token);
      return ChannelMetricResult.aggregate(followers, ids.stream()
          .map(id -> metric(() -> insight(get(base + id + "/insights", token,
              Map.of("metric", "views")), "views"))).toList());
    } catch (RestClientResponseException error) {
      return new ChannelMetricResult(followers, ChannelMetricResult.Value.unavailable(status(error)), null);
    } catch (RuntimeException error) {
      return new ChannelMetricResult(followers, ChannelMetricResult.Value.unavailable(FAILED), null);
    }
  }

  private List<String> recentInstagramVideos(String url, String token) {
    Set<String> ids = new LinkedHashSet<>();
    Set<String> cursors = new HashSet<>();
    var params = new HashMap<>(Map.of("fields", "id,media_type,timestamp", "limit", "25"));
    for (int page = 0; page < 3 && ids.size() < SAMPLE_LIMIT; page++) {
      var media = get(url, token, params);
      for (JsonNode item : graphItems(media)) {
        String id = item.path("id").asText("");
        if ("VIDEO".equals(item.path("media_type").asText()) && id.matches("[0-9]+")) ids.add(id);
      }
      if (!nextPage(media, params, cursors)) break;
    }
    return ids.stream().limit(SAMPLE_LIMIT).toList();
  }

  private ChannelMetricResult tiktokStats(String openId, String token, Set<String> scopes) {
    var followers = scopes.contains("user.info.stats") ? metric(() -> {
      var result = get(TIKTOK_API + "/user/info/", token, Map.of("fields", "open_id,follower_count"));
      requireTikTokResult(result);
      var user = result.path("data").path("user");
      if (!openId.equals(user.path("open_id").asText()))
        throw new ForbiddenException("TikTok account did not match");
      return user.path("follower_count");
    }) : ChannelMetricResult.Value.unavailable(PERMISSION_REQUIRED);
    if (!tiktokVideo || !scopes.contains("video.list"))
      return new ChannelMetricResult(followers, ChannelMetricResult.Value.unavailable(PERMISSION_REQUIRED), null);
    try {
      var result = http.post().uri(TIKTOK_API + "/video/list/?fields=id,view_count")
          .headers(headers -> headers.setBearerAuth(token))
          .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
          .body(Map.of("max_count", SAMPLE_LIMIT)).retrieve().body(JsonNode.class);
      requireTikTokResult(result);
      var videos = result.path("data").path("videos");
      if (!videos.isArray() && !videos.isMissingNode()) throw new IllegalStateException("Invalid videos");
      var hasMore = result.path("data").path("has_more");
      if (videos.isArray() && videos.isEmpty() && hasMore.isBoolean() && !hasMore.booleanValue())
        return ChannelMetricResult.noVideos(followers, "PLATFORM_API");
      var sample = new LinkedHashMap<String, ChannelMetricResult.Value>();
      for (JsonNode video : videos) {
        String id = video.path("id").asText("");
        if (id.matches("[0-9]+")) sample.putIfAbsent(id, ChannelMetricResult.Value.count(video.path("view_count")));
        if (sample.size() == SAMPLE_LIMIT) break;
      }
      return ChannelMetricResult.aggregate(followers, List.copyOf(sample.values()));
    } catch (RestClientResponseException error) {
      return new ChannelMetricResult(followers, ChannelMetricResult.Value.unavailable(status(error)), null);
    } catch (MetricPermissionException error) {
      return new ChannelMetricResult(followers, ChannelMetricResult.Value.unavailable(PERMISSION_REQUIRED), null);
    } catch (RuntimeException error) {
      return new ChannelMetricResult(followers, ChannelMetricResult.Value.unavailable(FAILED), null);
    }
  }

  private JsonNode graphItems(JsonNode response) {
    if (!response.path("data").isArray()) throw new IllegalStateException("Invalid media list");
    return response.path("data");
  }

  private boolean nextPage(JsonNode response, Map<String, String> parameters, Set<String> cursors) {
    String cursor = response.path("paging").path("cursors").path("after").asText("");
    if (response.path("paging").path("next").asText("").isBlank()
        || cursor.isBlank() || cursor.length() > 2048 || !cursors.add(cursor)) return false;
    parameters.put("after", cursor);
    return true;
  }

  private JsonNode insight(JsonNode response, String metric) {
    for (JsonNode item : response.path("data")) {
      if (metric.equals(item.path("name").asText())) {
        var seriesValue = item.path("values").path(0).path("value");
        return seriesValue.isMissingNode() ? item.path("total_value").path("value") : seriesValue;
      }
    }
    return com.fasterxml.jackson.databind.node.MissingNode.getInstance();
  }

  private ChannelMetricResult.Value metric(Supplier<JsonNode> read) {
    try {
      return ChannelMetricResult.Value.count(read.get());
    } catch (RestClientResponseException error) {
      return ChannelMetricResult.Value.unavailable(status(error));
    } catch (MetricPermissionException error) {
      return ChannelMetricResult.Value.unavailable(PERMISSION_REQUIRED);
    } catch (ForbiddenException error) {
      throw error;
    } catch (RuntimeException error) {
      return ChannelMetricResult.Value.unavailable(FAILED);
    }
  }

  private JsonNode get(String url, String token, Map<String, String> parameters) {
    var builder = UriComponentsBuilder.fromUriString(url);
    parameters.forEach((name, value) -> builder.queryParam(name, "{" + name + "}"));
    var result = http.get().uri(builder.encode().buildAndExpand(parameters).toUri())
        .headers(headers -> headers.setBearerAuth(token)).retrieve().body(JsonNode.class);
    if (result == null || !result.isObject()) throw new IllegalStateException("Invalid metric response");
    return result;
  }

  private void requireTikTokResult(JsonNode result) {
    if (result == null) throw new IllegalStateException("Invalid TikTok response");
    String code = result.path("error").path("code").asText("");
    if ("scope_not_authorized".equals(code) || "access_token_invalid".equals(code))
      throw new MetricPermissionException();
    if (!"ok".equals(code)) throw new IllegalStateException("TikTok metrics unavailable");
  }

  private static final class MetricPermissionException extends RuntimeException {}

  private ChannelMetricResult.Status status(RestClientResponseException error) {
    int status = error.getStatusCode().value();
    if (status == 401 || status == 403) return PERMISSION_REQUIRED;
    if (status == 400) {
      try {
        var body = error.getResponseBodyAs(JsonNode.class);
        int code = body == null ? 0 : body.path("error").path("code").asInt();
        if (code == 10 || code == 190 || code >= 200 && code < 300) return PERMISSION_REQUIRED;
      } catch (RuntimeException ignored) {
        // Do not expose provider error payloads.
      }
    }
    return FAILED;
  }

  private static RestClient client() {
    var factory = new SimpleClientHttpRequestFactory() {
      @Override
      protected void prepareConnection(java.net.HttpURLConnection connection, String method)
          throws java.io.IOException {
        super.prepareConnection(connection, method);
        connection.setInstanceFollowRedirects(false);
      }
    };
    factory.setConnectTimeout(5000);
    factory.setReadTimeout(5000);
    return RestClient.builder().requestFactory(factory).build();
  }
}
