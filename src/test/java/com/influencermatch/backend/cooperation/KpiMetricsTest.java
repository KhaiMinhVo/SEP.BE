package com.influencermatch.backend.cooperation;

import com.influencermatch.backend.campaign.model.HistoricalCampaign;
import com.influencermatch.backend.collaboration.model.CampaignOutcome;
import com.influencermatch.backend.cooperation.CooperationDtos.Kpi;
import com.influencermatch.backend.recommendation.engine.memory.BayesianHistoryScorer;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class KpiMetricsTest {
  private final List<Kpi> goals = List.of(new Kpi("LIKES",5L),new Kpi("VIEWS",100L),
      new Kpi("CLICKS",1L), new Kpi("SHARES",2L));

  @Test void validationAndOrdering() {
    assertThat(KpiMetrics.normalize(goals,null,null)).isEqualTo(KpiMetrics.normalize(goals.reversed(),null,null));
    assertThatThrownBy(() -> KpiMetrics.normalize(goals,"LIKES",5L)).isInstanceOf(RuntimeException.class);
    assertThatThrownBy(() -> KpiMetrics.normalize(List.of(goals.getFirst(),goals.getFirst()),null,null)).isInstanceOf(RuntimeException.class);
    assertThatThrownBy(() -> KpiMetrics.normalize(List.of(new Kpi("LIKES",0L)),null,null)).isInstanceOf(RuntimeException.class);
    assertThatThrownBy(() -> KpiMetrics.normalize(List.of(new Kpi("NEW",5L)),null,null)).isInstanceOf(RuntimeException.class);
    assertThat(KpiMetrics.normalize(List.of(),null,null)).isEmpty();
    assertThat(KpiMetrics.normalize(null,"LIKES",5L)).containsExactly(goals.getFirst());
  }

  @Test void missingIsNotZeroAndExtraViewsCannotOffsetMissingLikes() {
    var row = Map.of("kpis",goals);
    var actual = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
    assertThat(KpiMetrics.results(row,actual).get("kpiAchievementRate")).isNull();
    actual.put("likes",0).put("views",250).put("shares",2);
    assertThat(KpiMetrics.results(row,actual)).containsEntry("evaluatedKpis",3).containsEntry("achievedKpis",2);
    actual.put("clicks",1);
    var rate=(BigDecimal)KpiMetrics.results(row,actual).get("kpiAchievementRate");
    assertThat(rate).isEqualByComparingTo("0.75");
    var outcome=CampaignOutcome.builder().kpiAchievementRate(rate).build();
    var history=HistoricalCampaign.builder().outcome(outcome).build();
    var score=new BayesianHistoryScorer().score(List.of(history),"ENGAGEMENT");
    assertThat(score.sampleSize()).isOne();
    assertThat(score.pHat()).isEqualTo(0.5625);
    outcome.setRoi(BigDecimal.ONE);
    assertThat(new BayesianHistoryScorer().score(List.of(history),"ENGAGEMENT").pHat()).isEqualTo(0.625);
  }
}
