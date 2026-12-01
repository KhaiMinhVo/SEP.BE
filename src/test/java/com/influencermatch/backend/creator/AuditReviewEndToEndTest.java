package com.influencermatch.backend.creator;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.influencermatch.backend.creator.client.*;
import com.influencermatch.backend.creator.enums.MetricDataStatus;
import com.influencermatch.backend.creator.model.*;
import com.influencermatch.backend.creator.repository.*;
import com.influencermatch.backend.support.PostgresApiTestSupport;
import com.influencermatch.backend.user.enums.Role;
import java.math.BigDecimal;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.core.env.Environment;
import org.springframework.test.util.ReflectionTestUtils;

/** Browser -> Spring HTTP -> production Python audit -> PostgreSQL -> real Brand discovery. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT, properties={
    "spring.jpa.hibernate.ddl-auto=validate", "spring.flyway.enabled=true", "spring.jpa.show-sql=false",
    "application.bootstrap-admin.enabled=false", "application.oauth2.google.enabled=false",
    "application.vnpay.reconciliation-enabled=false", "application.vnpay.refund-enabled=false",
    "application.auth.creator-mock.enabled=false", "application.claim-email.dispatch-enabled=false",
    "application.meta.cleanup-enabled=false", "application.tiktok.cleanup-enabled=false",
    "application.brand-embedding.enabled=false", "application.campaign-embedding.enabled=false",
    "application.claim-email.encryption-key=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=",
    "logging.level.org.hibernate.SQL=OFF", "logging.level.com.influencermatch.backend=WARN",
    "logging.level.org.springframework=WARN", "logging.level.root=WARN", "spring.main.banner-mode=off"
})
class AuditReviewEndToEndTest extends PostgresApiTestSupport {
  @LocalServerPort int port;
  @Autowired Environment env;
  @Autowired CreatorRepository creators;
  @Autowired PublicCreatorMetricRepository metrics;
  @Autowired PostRepository posts;
  @Autowired com.influencermatch.backend.taxonomy.repository.NicheRepository niches;
  @MockBean AiServiceClient ai;

  PublicCreatorMetric fixture(String username,String displayName,String niche,String confidence,String caption) {
    var creator=creators.saveAndFlush(Creator.builder().platform("TIKTOK").externalId(UUID.randomUUID().toString())
        .userName(username).displayName(displayName).profileUrl("https://www.tiktok.com/@"+username).location("Vietnam").build());
    var now=LocalDateTime.now(ZoneOffset.UTC).withNano(0);
    var metric=metrics.saveAndFlush(PublicCreatorMetric.builder().creator(creator).creatorType("KOC")
        .niche(niche).category(niche.equals("UNKNOWN")?"UNKNOWN":"FOOD").dataConfidence(new BigDecimal(confidence))
        .followers(25000L).avgViews(new BigDecimal("10000")).avgLikes(new BigDecimal("200"))
        .engagementRate(new BigDecimal("0.02")).collectedAt(now).observedAt(now)
        .contentSummary("Nội dung ẩm thực đã lưu").freshnessStatus(MetricDataStatus.FRESH).build());
    if(caption!=null) for(int n=0;n<(username.contains("review")?5:3);n++) posts.saveAndFlush(Post.builder().creator(creator)
        .platformPostId(UUID.randomUUID().toString()).caption(caption+" "+n).postUrl("https://example.test/post/"+n)
        .views(10000L).likes(200L).comments(30L).shares(10L).postedAt(now.minusDays(n).toString()).build());
    return metric;
  }

  @Test void realBrowserDecisionsChangeRealDiscoveryAndSurviveReload() throws Exception {
    when(ai.getEmbedding(anyString())).thenReturn(List.of());
    var manager=account(Role.DATA_MANAGER);var brandUser=account(Role.BRAND);
    var brand=createBrand(brandUser);var campaign=createCampaign(brandUser,brand);
    jdbc.update("update campaign set name='Rà soát dữ liệu',product_service='Ẩm thực',niches=array['FOOD'],locations='{}',platforms=array['TIKTOK'] where id=?",campaign);
    String nicheName="Ẩm thực & Nhà hàng";
    if(niches.findByNameIgnoreCaseAndActiveTrue(nicheName).isEmpty()) {
      var niche=new com.influencermatch.backend.taxonomy.model.Niche();niche.setName(nicheName);niches.saveAndFlush(niche);
    }
    var keep=fixture("audit_food_review","Người trải nghiệm món ăn","UNKNOWN","0.3","Mình review quán ăn, trải nghiệm món ăn thực tế, ưu điểm là ngon và mình đánh giá rất tốt.");
    var exclude=fixture("audit_food_store","Gian hàng đồ ăn chính hãng","FOOD","0.95","Cửa hàng bán sỉ đồ ăn, đặt hàng inbox, chốt đơn ngay, giá sỉ freeship, liên hệ mua hàng.");
    var insufficient=fixture("audit_food_unknown","Tài khoản cần bổ sung","UNKNOWN","0.3",null);
    var temporary=Files.createTempDirectory("audit-review-e2e-");
    var crawlerRoot=Path.of(System.getProperty("audit.crawler.root","C:/Crawl data"));
    var frontendRoot=Path.of(System.getProperty("audit.frontend.root","C:/FrontEnd InfluencerMatch"));
    Process python=null;
    try(var socket=new java.net.ServerSocket(0)) {
      int crawlerPort=socket.getLocalPort();socket.close();
      var pythonCommand=new ProcessBuilder(crawlerRoot.resolve("venv/Scripts/python.exe").toString(),crawlerRoot.resolve("tests/integration/audit_http_server.py").toString());
      pythonCommand.directory(temporary.toFile());
      var pythonEnv=pythonCommand.environment();
      var db=URI.create(env.getRequiredProperty("spring.datasource.url").substring(5));
      pythonEnv.put("PYTHONPATH",crawlerRoot.toString());pythonEnv.put("PYTHON_DOTENV_DISABLED","1");
      pythonEnv.put("DB_HOST",db.getHost());pythonEnv.put("DB_PORT",Integer.toString(db.getPort()));
      pythonEnv.put("DB_NAME",db.getPath().substring(1));pythonEnv.put("DB_USER",env.getRequiredProperty("spring.datasource.username"));
      pythonEnv.put("DB_PASSWORD",env.getRequiredProperty("spring.datasource.password"));
      pythonEnv.remove("DATABASE_URL");pythonEnv.remove("NORMALIZATION_DATABASE_URL");
      pythonEnv.put("DB_NORMALIZATION_API_KEY","isolated-audit-test-key");pythonEnv.put("AUDIT_E2E_PORT",Integer.toString(crawlerPort));
      pythonEnv.put("AUDIT_REPORT_PATH",temporary.resolve("reports.json").toString());pythonEnv.put("CANDIDATE_STAGING_PATH",temporary.resolve("staging.db").toString());
      pythonEnv.put("TESTING","1");pythonEnv.put("HF_HUB_OFFLINE","1");pythonEnv.put("TRANSFORMERS_OFFLINE","1");
      pythonEnv.put("PYTHONUNBUFFERED","1");
      python=pythonCommand.redirectErrorStream(true).redirectOutput(temporary.resolve("crawler.log").toFile()).start();
      var client=HttpClient.newHttpClient();boolean ready=false;
      for(int i=0;i<360 && python.isAlive();i++) {
        try {ready=client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+crawlerPort+"/health")).timeout(Duration.ofSeconds(1)).GET().build(),HttpResponse.BodyHandlers.discarding()).statusCode()==200;}catch(Exception ignored){}
        if(ready)break;Thread.sleep(500);
      }
      assertThat(ready).as("Python quality API ready; logs: %s",temporary.resolve("crawler.log")).isTrue();
      var realCrawler=new CrawlerServiceClient("http://127.0.0.1:"+crawlerPort+"/api/v1/crawl");
      ReflectionTestUtils.setField(realCrawler,"normalizationApiKey","isolated-audit-test-key");
      // Delegate to the production HTTP client; no fabricated audit response.
      when(crawler.reclassifyStoredDatabaseContent(anyMap())).thenAnswer(call->realCrawler.reclassifyStoredDatabaseContent(call.getArgument(0)));
      when(crawler.latestDatabaseContentAudit()).thenAnswer(call->realCrawler.latestDatabaseContentAudit());
      var fixture=temporary.resolve("browser.json");
      Files.writeString(fixture,json.writeValueAsString(Map.of("api","http://127.0.0.1:"+port,
          "managerToken",jwt.generateToken(manager),"managerId",manager.getId(),"brandToken",jwt.generateToken(brandUser),
          "campaignId",campaign,"keepId",keep.getCreator().getId(),"excludeId",exclude.getCreator().getId(),
          "insufficientId",insufficient.getCreator().getId(),"niche",nicheName,"artifacts",temporary.toString())));
      var browserCommand=new ProcessBuilder("node",frontendRoot.resolve("tests/auditReview.e2e.mjs").toString()).directory(frontendRoot.toFile());
      browserCommand.environment().put("AUDIT_E2E_FIXTURE",fixture.toString());
      var browser=browserCommand.redirectErrorStream(true).redirectOutput(temporary.resolve("browser.log").toFile()).start();
      boolean done=browser.waitFor(180,TimeUnit.SECONDS);
      if(!done)browser.destroyForcibly();
      assertThat(done).as("Browser finished; logs: %s",temporary.resolve("browser.log")).isTrue();
      assertThat(browser.exitValue()).as("Browser end-to-end assertions; logs: %s",temporary.resolve("browser.log")).isZero();
      var kept=metrics.findById(keep.getId()).orElseThrow();var excluded=metrics.findById(exclude.getId()).orElseThrow();
      assertThat(kept.getCreatorType()).isEqualTo("KOC");assertThat(kept.getNiche()).isEqualTo(nicheName);
      assertThat(kept.getDataConfidence()).isEqualByComparingTo("0.3");
      assertThat(excluded.getCreatorType()).isEqualTo("BRAND");
      assertThat(posts.findByCreatorId(exclude.getCreator().getId())).hasSize(3);
      assertThat(jdbc.queryForObject("select count(*) from audit_log where entity_id in (?,?) and action in ('KEEP_AUDITED_CREATOR','EXCLUDE_AUDITED_CREATOR')",Integer.class,keep.getId(),exclude.getId())).isEqualTo(2);
      assertThat(metrics.findById(insufficient.getId()).orElseThrow().getQualityReviewedAt()).isNull();
      System.out.println("PASS real E2E: Python audit + browser decisions + persisted PostgreSQL history + both Brand discovery routes; artifacts: "+temporary);
    } finally {if(python!=null)python.destroyForcibly();}
  }
}
