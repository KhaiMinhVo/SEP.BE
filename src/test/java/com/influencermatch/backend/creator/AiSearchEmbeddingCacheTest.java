package com.influencermatch.backend.creator;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import com.influencermatch.backend.creator.client.AiServiceClient;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class AiSearchEmbeddingCacheTest {
  private final RestClient.Builder builder = RestClient.builder().baseUrl("https://ai.test");
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final AiServiceClient client = new AiServiceClient("https://ai.test");

  AiSearchEmbeddingCacheTest() {
    ReflectionTestUtils.setField(client, "searchRestClient", builder.build());
  }

  private static String response(int size, float value) {
    return "{\"vector\":" + Collections.nCopies(size, value) + "}";
  }

  @Test void repeatedSearchUsesImmutableCachedVectorAndDistinctQueriesRemainSeparate() {
    server.expect(requestTo("https://ai.test/embed"))
        .andExpect(content().json("{\"text\":\"beauty\"}"))
        .andRespond(withSuccess(response(768, 0.1f), MediaType.APPLICATION_JSON));
    server.expect(requestTo("https://ai.test/embed"))
        .andExpect(content().json("{\"text\":\"food\"}"))
        .andRespond(withSuccess(response(768, 0.2f), MediaType.APPLICATION_JSON));

    var vector = client.getEmbedding("beauty");
    assertThat(client.getEmbedding("beauty")).isSameAs(vector);
    assertThatThrownBy(() -> vector.set(0, 2.0f))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThat(client.getEmbedding("food")).containsOnly(0.2f);
    server.verify();
  }

  @Test void failuresAndInvalidVectorsAreRetriedOnNextSearch() {
    server.expect(requestTo("https://ai.test/embed")).andRespond(withServerError());
    server.expect(requestTo("https://ai.test/embed"))
        .andRespond(withSuccess(response(768, 0), MediaType.APPLICATION_JSON));
    server.expect(requestTo("https://ai.test/embed"))
        .andRespond(withSuccess(response(2, 0.1f), MediaType.APPLICATION_JSON));
    server.expect(requestTo("https://ai.test/embed"))
        .andRespond(withSuccess(response(768, 0.1f), MediaType.APPLICATION_JSON));

    assertThat(client.getEmbedding("beauty")).isEmpty();
    client.getEmbedding("beauty");
    client.getEmbedding("beauty");
    assertThat(client.getEmbedding("beauty")).hasSize(768).containsOnly(0.1f);
    assertThat(client.getEmbedding("beauty")).hasSize(768);
    server.verify();
  }

  @Test void cacheEvictsOldestQueryAtCapacity() {
    for (int i = 0; i < 258; i++) {
      server.expect(requestTo("https://ai.test/embed"))
          .andRespond(withSuccess(response(768, 0.1f), MediaType.APPLICATION_JSON));
    }
    for (int i = 0; i < 257; i++) client.getEmbedding("query " + i);
    assertThat(client.getEmbedding("query 256")).hasSize(768);
    assertThat(client.getEmbedding("query 0")).hasSize(768);
    server.verify();
  }

  @Test void stalledSearchProviderReturnsFallbackWithinSearchTimeout() throws Exception {
    var provider = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
    var release = new java.util.concurrent.CountDownLatch(1);
    provider.createContext("/embed", exchange -> {
      try { release.await(5, java.util.concurrent.TimeUnit.SECONDS); }
      catch (InterruptedException e) { Thread.currentThread().interrupt(); }
      finally { exchange.close(); }
    });
    provider.start();
    try {
      var slowClient = new AiServiceClient("http://127.0.0.1:" + provider.getAddress().getPort(),
          java.time.Duration.ofMillis(200), java.time.Duration.ofMillis(200));
      org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(3),
          () -> assertThat(slowClient.getEmbedding("beauty")).isEmpty());
    } finally {
      release.countDown();
      provider.stop(0);
    }
  }
}
