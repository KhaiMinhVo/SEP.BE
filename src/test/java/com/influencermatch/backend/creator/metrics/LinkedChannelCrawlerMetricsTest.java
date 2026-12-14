package com.influencermatch.backend.creator.metrics;

import static com.influencermatch.backend.creator.metrics.ChannelMetricResult.Status.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencermatch.backend.creator.client.CrawlerServiceClient;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class LinkedChannelCrawlerMetricsTest {
  @Test
  void missingSampleAndConfirmedEmptyChannelHaveDifferentResults() {
    var builder = RestClient.builder().baseUrl("https://crawler.example.test");
    var server = MockRestServiceServer.bindTo(builder).build();
    var client = new CrawlerServiceClient(builder.build());
    ReflectionTestUtils.setField(client, "normalizationApiKey", "fixture-key");
    var crawler = new LinkedChannelCrawlerMetrics(client);
    var response = new ObjectMapper().createObjectNode()
        .put("status", "success").put("platform", "TIKTOK").put("author_id", "123")
        .put("videoCount", 0).putNull("avgViews");
    server.expect(requestTo("https://crawler.example.test/test-scrape"))
        .andRespond(withSuccess(response.toString(), MediaType.APPLICATION_JSON));
    server.expect(requestTo("https://crawler.example.test/test-scrape"))
        .andRespond(withSuccess(response.put("avgViews", 0).toString(), MediaType.APPLICATION_JSON));
    server.expect(requestTo("https://crawler.example.test/test-scrape"))
        .andRespond(withSuccess(response.put("videoCount", 2).toString(), MediaType.APPLICATION_JSON));

    var unknown = crawler.collect("TIKTOK", "123", "demo");
    assertThat(unknown.views().status()).isEqualTo(NO_DATA);
    assertThat(unknown.views().number()).isNull();
    assertThat(unknown.sampleSize()).isNull();

    var empty = crawler.collect("TIKTOK", "123", "demo");
    assertThat(empty.views().status()).isEqualTo(AVAILABLE);
    assertThat(empty.views().number()).isZero();
    assertThat(empty.sampleSize()).isZero();

    var measured = crawler.collect("TIKTOK", "123", "demo");
    assertThat(measured.views().status()).isEqualTo(AVAILABLE);
    assertThat(measured.views().number()).isZero();
    assertThat(measured.sampleSize()).isEqualTo(2);
    server.verify();
  }
}
