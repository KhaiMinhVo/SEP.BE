package com.influencermatch.backend.creator.metrics;

import static com.influencermatch.backend.creator.metrics.ChannelMetricResult.Status.*;

import com.influencermatch.backend.creator.client.CrawlerServiceClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

@Slf4j
@Component
@RequiredArgsConstructor
class LinkedChannelCrawlerMetrics {
  private final CrawlerServiceClient crawler;

  ChannelMetricResult collect(String platform, String externalId, String username) {
    String target = "FACEBOOK".equals(platform) ? externalId
        : username == null ? "" : username.strip().replaceFirst("^@", "");
    if (!externalId.matches("[0-9]{1,255}")
        || (!"FACEBOOK".equals(platform) && !target.matches("[A-Za-z0-9_.]{1,100}")))
      return ChannelMetricResult.failed(NO_DATA);

    try {
      var response = crawler.linkedChannelMetrics(target, platform, externalId);
      if (response == null || !"success".equals(response.path("status").asText())
          || !platform.equals(response.path("platform").asText())
          || !externalId.equals(response.path("author_id").asText())) {
        log.warn("Linked channel crawl failed: platform={}, reason=UNEXPECTED_RESPONSE", platform);
        return ChannelMetricResult.failed(FAILED);
      }

      var followers = ChannelMetricResult.Value.count(response.path("followers"));
      if (followers.number() != null)
        followers = new ChannelMetricResult.Value(followers.number(), AVAILABLE, "CRAWLER");

      var views = response.path("avgViews");
      var count = response.path("videoCount");
      if (!count.isIntegralNumber() || !count.canConvertToInt()
          || count.intValue() < 0 || count.intValue() > 5)
        return ChannelMetricResult.failed(FAILED);
      if (count.intValue() == 0 && views.isNull())
        return new ChannelMetricResult(followers, ChannelMetricResult.Value.unavailable(NO_DATA), null);
      if (count.intValue() == 0 && views.isNumber() && views.decimalValue().signum() == 0)
        return ChannelMetricResult.noVideos(followers, "CRAWLER");
      if (count.intValue() == 0 || !views.isNumber() || !Double.isFinite(views.asDouble())
          || views.decimalValue().signum() < 0 || views.asDouble() >= 1e22)
        return new ChannelMetricResult(followers, ChannelMetricResult.Value.unavailable(FAILED), null);
      return new ChannelMetricResult(followers,
          new ChannelMetricResult.Value(views.decimalValue(), AVAILABLE, "CRAWLER"), count.intValue());
    } catch (RestClientResponseException error) {
      log.warn("Linked channel crawl failed: platform={}, upstreamStatus={}", platform, error.getStatusCode().value());
      return ChannelMetricResult.failed(FAILED);
    } catch (ResourceAccessException error) {
      log.warn("Linked channel crawl failed: platform={}, reason=CONNECTION_OR_TIMEOUT", platform);
      return ChannelMetricResult.failed(FAILED);
    } catch (RuntimeException error) {
      log.warn("Linked channel crawl failed: platform={}, errorType={}", platform, error.getClass().getSimpleName());
      return ChannelMetricResult.failed(FAILED);
    }
  }
}
