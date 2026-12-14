package com.influencermatch.backend.recommendation.research.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.influencermatch.backend.recommendation.research.contracts.CampaignCreatorSnapshot;
import com.influencermatch.backend.recommendation.research.contracts.CandidateUniverse;
import com.influencermatch.backend.recommendation.research.contracts.CandidateUniverse.CandidateEntry;
import com.influencermatch.backend.recommendation.research.contracts.ExtendedCampaignSnapshot;
import com.influencermatch.backend.recommendation.research.contracts.HistoricalCollaborationEvidence;
import com.influencermatch.backend.recommendation.research.contracts.MetricObservation;
import com.influencermatch.backend.recommendation.research.contracts.ObservedCreatorContextExtension;
import com.influencermatch.backend.recommendation.research.contracts.ObservedEvidenceRecord;
import com.influencermatch.backend.recommendation.research.contracts.ResearchEnums.DataOrigin;
import com.influencermatch.backend.recommendation.research.contracts.ResearchEnums.HardEligibilityStatus;
import com.influencermatch.backend.recommendation.research.contracts.ResearchEnums.MeasurementCompleteness;
import com.influencermatch.backend.recommendation.research.contracts.ResearchEnums.MetricAvailability;
import com.influencermatch.backend.recommendation.research.contracts.ResearchEnums.MetricUnit;
import com.influencermatch.backend.recommendation.research.eval.ExperimentRunner.ResearchScorer;
import com.influencermatch.backend.recommendation.research.scorer.EvidenceConditionedShrinkageScorer;
import com.influencermatch.backend.recommendation.research.scorer.EvidenceConditionedShrinkageScorer.PriorMode;
import com.influencermatch.backend.recommendation.research.scorer.OfflineLegacyFourMemoryScorer.ExcludedCandidateRecord;
import com.influencermatch.backend.recommendation.research.scorer.OfflineLegacyFourMemoryScorer.OfflineScoringResult;
import com.influencermatch.backend.recommendation.research.scorer.OfflineLegacyFourMemoryScorer.ScoredCandidateRecord;
import com.influencermatch.backend.recommendation.research.scorer.ResearchBaselineScorers;
import com.influencermatch.backend.recommendation.research.scorer.ResearchBaselineScorers.BaselineMethod;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StudyBCaseRunnerTest {

  private static final Instant AS_OF = Instant.parse("2026-11-28T14:00:00Z");
  private static final Instant HIST_TIME = Instant.parse("2026-09-15T10:00:00Z");

  private static final UUID BRAND_A_ID = UUID.fromString("21b74996-b7f2-4c06-a317-05b90727c5c6");
  private static final UUID CAMPAIGN_A_ID = UUID.fromString("df17efb8-21ca-4e61-8046-8532b6079aff");

  private static final UUID BRAND_B_ID = UUID.fromString("5a0dcbbd-0b19-4717-bccc-eb7aa9942177");
  private static final UUID CAMPAIGN_B_ID = UUID.fromString("90752d32-a7c6-4b70-92cf-45f6bce4accb");

  private record RealCreator(
      UUID id,
      String userName,
      String category,
      String niche,
      double followers,
      double avgViews,
      double avgLikes,
      double engagementRate,
      Double m3BrandA,
      Double m3BrandB) {}

  private static final List<RealCreator> CREATORS = List.of(
      new RealCreator(UUID.fromString("f7f73556-0ce0-4423-923e-8ac3edf4e283"), "baochitravel", "TRAVEL", "Thực phẩm,Trang phục,Sức khỏe và Làm đẹp", 618400, 20933.33, 2052.67, 0.0038, 55.40, 53.58),
      new RealCreator(UUID.fromString("0860e884-98b1-47b7-b3b5-9b5d722c279a"), "chang_shu_go", "FASHION", "FASHION, Sức khỏe và Làm đẹp", 1800000, 361466.67, 26645.00, 0.0170, null, null),
      new RealCreator(UUID.fromString("7fcfd133-181c-45b2-b28f-5d72f548cc88"), "chunnoine", "TECH", "Đánh giá đồ gia dụng và phụ kiện", 62800, 193.33, 3.00, 0.0001, 56.85, 57.81),
      new RealCreator(UUID.fromString("30e3d79f-bded-495b-adba-52d64bbff90b"), "elcondorsquest", "FOOD", "FOOD", 14000, 672529.33, 159751.67, 12.8576, null, null),
      new RealCreator(UUID.fromString("e3ac4f6f-88c2-41b1-968c-d9f20115db2f"), "girlbossinred", "UNKNOWN", "Thời trang & Phụ kiện", 83200, 4086.00, 486.67, 0.0060, 50.44, null),
      new RealCreator(UUID.fromString("c5147075-e179-42ce-9296-8af377417f67"), "hannaholala", "BEAUTY", "BEAUTY", 2100000, 223900.00, 12569.67, 0.0061, 55.72, 52.90),
      new RealCreator(UUID.fromString("68a4746e-2fd4-4eea-a827-a5b5d123b89d"), "jojojolynlynlyn", "FASHION", "FASHION", 78100, 13884.67, 435.83, 0.0063, 51.05, 53.20),
      new RealCreator(UUID.fromString("7f47134b-0a8b-4281-8ff7-60b0b1f8a128"), "khoailangthang", "TRAVEL", "Du lịch trải nghiệm", 3700000, 257733.33, 22666.67, 0.0067, 54.93, 54.11),
      new RealCreator(UUID.fromString("727a7603-5371-4e75-ad67-ee93ad5009f3"), "kimanhne_36", "BEAUTY", "BEAUTY, LIFESTYLE", 2100000, 798933.33, 72625.00, 0.0369, 57.67, 54.82),
      new RealCreator(UUID.fromString("447f4247-bccd-4bee-81ee-1d0d5504a7e9"), "luongquynhnhu148", "FASHION", "FASHION", 2500000, 1098333.33, 88867.00, 0.0380, 54.59, null),
      new RealCreator(UUID.fromString("9960ed5f-4580-4b2b-9246-f44b34b29e86"), "murceydez", "Du lịch & Trải nghiệm", "Du lịch & Trải nghiệm, Làm đẹp & Mỹ phẩm, Thời trang & Phụ kiện, Đồ da", 13000, 1068.33, 114.67, 0.0090, 60.98, null),
      new RealCreator(UUID.fromString("35e5dfc6-4573-4578-b876-ab670eb5cdbb"), "myk_ym", "FOOD", "FOOD", 27900, 265666.67, 2281.00, 0.1015, null, null),
      new RealCreator(UUID.fromString("5be146d5-6d77-408c-9671-95501750b474"), "ngoc.matcha", "BEAUTY", "Sức khỏe và Làm đẹp", 4300000, 11997.67, 109.67, 0.0000, 63.29, 59.79),
      new RealCreator(UUID.fromString("bd83580a-9ff6-4222-bd74-92b67e85f92f"), "ngvanhieu_", "BEAUTY", "BEAUTY, HEALTH", 2100000, 290800.00, 25487.67, 0.0135, 56.27, 58.35),
      new RealCreator(UUID.fromString("6607376f-a2b2-4882-8801-08b9fd2199b7"), "rosekwon", "Làm đẹp & Mỹ phẩm", "Làm đẹp & Mỹ phẩm, Du lịch & Trải nghiệm, Đồ da, Thời trang & Phụ kiện", 32200, 58528.08, 2079.17, 0.0714, 58.17, 59.08),
      new RealCreator(UUID.fromString("390dd5b4-e080-4a0b-957e-ea8bdb6c96a1"), "tienbeols87", "TECH", "GADGETS", 311400, 599.33, 7.00, 0.0000, null, null),
      new RealCreator(UUID.fromString("44c595d7-4f07-4de7-95b3-b62d46584fbd"), "truongtrinh0610", "EDUCATION", "STUDY_TIPS", 14000, 12792.33, 12.33, 0.0013, null, null),
      new RealCreator(UUID.fromString("363a498d-fa49-4696-8e23-95a8df2374ef"), "two_peas_abroad", "TRAVEL", "Du lịch & Trải nghiệm", 92600, 22824.92, 1108.50, 0.0172, 61.64, 57.96),
      new RealCreator(UUID.fromString("b5b5dc5f-fd0b-413a-8c93-3b86d4390476"), "whyinthailand", "TRAVEL", "Du lịch & Trải nghiệm", 52100, 112265.25, 12821.83, 0.3206, 51.64, 55.69)
  );

  @Test
  void runFivePoliciesOnRealStudyBData() throws IOException {
    List<ResearchScorer> scorers = List.of(
        EvidenceConditionedShrinkageScorer.asResearchScorer(PriorMode.EMPIRICAL_OBSERVED, false),
        ResearchBaselineScorers.create(BaselineMethod.LEGACY_REFERENCE_V1, false, false),
        ResearchBaselineScorers.create(BaselineMethod.NEUTRAL_IMPUTATION_BASELINE_V1, false, false),
        ResearchBaselineScorers.create(BaselineMethod.AVAILABLE_FEATURE_RENORMALISATION_BASELINE_V1, false, false),
        ResearchBaselineScorers.create(BaselineMethod.STRICT_GATING_BASELINE_V1, false, false)
    );

    Path outDir = Path.of("d:\\SEP_NCKH_G8\\results");
    Files.createDirectories(outDir);

    runBrandCase("Brand_A", BRAND_A_ID, CAMPAIGN_A_ID, List.of("Lifestyle", "traveling"),
        true, scorers, outDir.resolve("study_b_brand_a_5policies.csv"));
    runBrandCase("Brand_B", BRAND_B_ID, CAMPAIGN_B_ID, List.of("fashion", "travel"),
        false, scorers, outDir.resolve("study_b_brand_b_5policies.csv"));
  }

  private void runBrandCase(
      String label,
      UUID brandId,
      UUID campaignId,
      List<String> niches,
      boolean isBrandA,
      List<ResearchScorer> scorers,
      Path outputCsv) throws IOException {

    Map<UUID, String> idToUser = new HashMap<>();
    List<ObservedEvidenceRecord> obsList = new ArrayList<>();
    List<CandidateEntry> entries = new ArrayList<>();
    Map<UUID, ObservedCreatorContextExtension> extMap = new HashMap<>();

    for (RealCreator c : CREATORS) {
      idToUser.put(c.id(), c.userName());
      obsList.add(new ObservedEvidenceRecord(
          ObservedEvidenceRecord.SCHEMA_VERSION,
          c.id(),
          c.id(),
          "TIKTOK",
          DataOrigin.REAL,
          "study-b-real-v1",
          AS_OF,
          AS_OF,
          obs(c.followers(), MetricUnit.COUNT),
          obs(c.avgViews(), MetricUnit.COUNT),
          obs(c.avgLikes(), MetricUnit.COUNT),
          missing(MetricUnit.COUNT),
          missing(MetricUnit.COUNT),
          obs(c.engagementRate(), MetricUnit.DECIMAL_RATIO),
          List.of()
      ));

      entries.add(new CandidateEntry(
          c.id(), c.id(), "TIKTOK", HardEligibilityStatus.ELIGIBLE, List.of("SHORTLIST")));

      Double m3 = isBrandA ? c.m3BrandA() : c.m3BrandB();
      MetricObservation semObs = (m3 != null)
          ? obs((m3 / 100.0) * 2.0 - 1.0, MetricUnit.COSINE_SIMILARITY)
          : missing(MetricUnit.COSINE_SIMILARITY);

      extMap.put(c.id(), new ObservedCreatorContextExtension(
          ObservedCreatorContextExtension.SCHEMA_VERSION,
          c.id(),
          DataOrigin.REAL,
          c.niche(),
          c.category(),
          semObs,
          AS_OF,
          AS_OF
      ));
    }

    // Form 1 real historical collaborations (T and K observed, R not recorded in Form 1 -> MISSING)
    List<HistoricalCollaborationEvidence> history = List.of(
        hist("baochitravel", BRAND_A_ID, UUID.fromString("11111111-1111-1111-1111-1111111111a1"), "f7f73556-0ce0-4423-923e-8ac3edf4e283"),
        hist("girlbossinred-A", BRAND_A_ID, UUID.fromString("11111111-1111-1111-1111-1111111111a2"), "e3ac4f6f-88c2-41b1-968c-d9f20115db2f"),
        hist("murceydez-A", BRAND_A_ID, UUID.fromString("11111111-1111-1111-1111-1111111111a3"), "9960ed5f-4580-4b2b-9246-f44b34b29e86"),
        hist("girlbossinred-B", BRAND_B_ID, UUID.fromString("22222222-2222-2222-2222-2222222222b1"), "e3ac4f6f-88c2-41b1-968c-d9f20115db2f"),
        hist("rosekwon-B", BRAND_B_ID, UUID.fromString("22222222-2222-2222-2222-2222222222b2"), "6607376f-a2b2-4882-8801-08b9fd2199b7")
    );

    CampaignCreatorSnapshot base = new CampaignCreatorSnapshot(
        CampaignCreatorSnapshot.SCHEMA_VERSION,
        "study-b-" + label.toLowerCase(Locale.ROOT),
        campaignId,
        "AWARENESS",
        List.of("TIKTOK"),
        niches,
        null,
        null,
        isBrandA ? 1200.0 : 1800.0,
        AS_OF,
        DataOrigin.REAL,
        obsList,
        history
    );

    ExtendedCampaignSnapshot snapshot = new ExtendedCampaignSnapshot(
        ExtendedCampaignSnapshot.SCHEMA_VERSION,
        base,
        brandId,
        List.of(),
        extMap
    );

    CandidateUniverse universe = new CandidateUniverse(
        CandidateUniverse.SCHEMA_VERSION,
        campaignId,
        base.snapshotId(),
        DataOrigin.REAL,
        "SHORTLIST",
        entries
    );

    StringBuilder csv = new StringBuilder();
    csv.append("brand,method,rank,pool,user_name,creator_id,match_score,sm1,sm2,sm3,sm4,confidence_tier,m1_availability,m4_source\n");

    System.out.println("\n================ " + label + " (19 real creators + Form 1 history) ================");
    for (ResearchScorer scorer : scorers) {
      OfflineScoringResult res = scorer.score(snapshot, universe);
      assertThat(res).isNotNull();

      List<ScoredCandidateRecord> combined = new ArrayList<>();
      combined.addAll(res.mainRanked());
      combined.addAll(res.provisionalRanked());
      combined.sort(Comparator.comparingDouble(ScoredCandidateRecord::matchScore).reversed());

      System.out.printf("%n--- Policy: %s (main=%d, provisional=%d, excluded=%d) ---%n",
          scorer.scorerVersion(), res.mainRanked().size(), res.provisionalRanked().size(), res.excluded().size());

      int rank = 1;
      for (ScoredCandidateRecord rec : combined) {
        String uname = idToUser.get(rec.creatorId());
        System.out.printf(Locale.US,
            "  #%02d %-18s [%s] score=%6.2f (M1=%5.2f M2=%5.2f M3=%5.2f M4=%5.2f) conf=%s m1=%s m4=%s%n",
            rank, uname, rec.routing(), rec.matchScore(),
            rec.sm1() * 100.0, rec.sm2() * 100.0, rec.sm3() * 100.0, rec.sm4() * 100.0,
            rec.confidenceTier(), rec.m1Availability(), rec.m4Source());
        csv.append(String.format(Locale.US,
            "%s,%s,%d,%s,%s,%s,%.4f,%.4f,%.4f,%.4f,%.4f,%s,%s,%s%n",
            label, scorer.scorerVersion(), rank, rec.routing(), uname, rec.creatorId(),
            rec.matchScore(), rec.sm1() * 100.0, rec.sm2() * 100.0, rec.sm3() * 100.0, rec.sm4() * 100.0,
            rec.confidenceTier(), rec.m1Availability(), rec.m4Source()));
        rank++;
      }
      for (ExcludedCandidateRecord ex : res.excluded()) {
        String uname = idToUser.get(ex.creatorId());
        System.out.printf("  [EXCLUDED] %-18s reason=%s%n", uname, ex.reasons());
      }
    }

    Files.writeString(outputCsv, csv.toString(), StandardCharsets.UTF_8);
  }

  private static HistoricalCollaborationEvidence hist(String tag, UUID brandId, UUID collabId, String creatorUuid) {
    return new HistoricalCollaborationEvidence(
        HistoricalCollaborationEvidence.SCHEMA_VERSION,
        collabId,
        UUID.fromString(creatorUuid),
        UUID.fromString(creatorUuid),
        brandId,
        UUID.nameUUIDFromBytes(tag.getBytes(StandardCharsets.UTF_8)),
        DataOrigin.REAL,
        HIST_TIME,
        HIST_TIME,
        1,
        "COMPLETED",
        missing(MetricUnit.DECIMAL_RATIO),
        obs(1.0, MetricUnit.DECIMAL_RATIO),
        obs(1.0, MetricUnit.DECIMAL_RATIO),
        missing(MetricUnit.DECIMAL_RATIO)
    );
  }

  private static MetricObservation obs(double val, MetricUnit unit) {
    MeasurementCompleteness comp = MeasurementCompleteness.FULL;
    MetricAvailability avail = (val == 0.0) ? MetricAvailability.OBSERVED_ZERO : MetricAvailability.OBSERVED;
    return new MetricObservation(val, unit, avail, comp, 1, 1, "study-b-real-export", AS_OF, AS_OF, null);
  }

  private static MetricObservation missing(MetricUnit unit) {
    return new MetricObservation(null, unit, MetricAvailability.MISSING, MeasurementCompleteness.NONE,
        0, 1, "study-b-real-export", AS_OF, AS_OF, null);
  }
}
