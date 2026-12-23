package com.influencermatch.backend.copilot.adapters.commercial;

import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencermatch.backend.cooperation.CommercialReadService.*;
import com.influencermatch.backend.copilot.context.AuthorizedCopilotContext;
import com.influencermatch.backend.copilot.core.CopilotDomain;
import com.influencermatch.backend.copilot.dto.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class CommercialDecisionCopilotTest {
  private final Instant now=Instant.parse("2026-01-01T00:00:00Z");
  private final CommercialReport report=new CommercialReport(new AuthorizedCopilotContext(
      "test",CopilotDomain.COMMERCIAL,"WF-02",UUID.randomUUID(),"CAMPAIGN",null,null,"vi",null),
      null,null,Clock.fixed(now,ZoneOffset.UTC));
  private final List<CopilotSectionDto> sections=new ArrayList<>();
  private static BigDecimal m(int n) { return BigDecimal.valueOf(n*1000000L); }
  private Candidate creator(String name,String handle,int fee,String stage,Instant due) {
    return new Candidate(UUID.randomUUID(),List.of(name),List.of(handle),m(fee),stage,due,stage.startsWith("SIGN"));
  }
  private final Candidate a=creator("Khải Minh","km",7,"COUNTER",null);
  private final Candidate b=creator("Khánh Vy","kv",5,"WAIT",now.plus(Duration.ofHours(24)));
  private final Candidate c=creator("Ngân Beauty","nb",4,"WAIT",now.plus(Duration.ofHours(72)));
  private final List<Candidate> group=List.of(a,b,c);

  private Map<String,Object> proposal(int fee,int target,String type,int day) {
    var items=new ObjectMapper().createArrayNode();
    items.addObject().put("dueAt","2026-01-"+day+"T10:00:00Z").put("quantity",1);
    return Map.of("fee",m(fee),"kpiType",type,"kpiTarget",target,"deliverables",items,"terms","private-"+day);
  }

  private List<CopilotFactDto> analyze(int target,String type) {
    return new NegotiationAnalysisService(report,"now").analyze(Map.of(
        "previousSentProposal",proposal(6,10000,"VIEWS",11),
        "lastSentProposal",proposal(7,target,type,17)),LocalDate.of(2026,1,16));
  }

  @Test void comparesTargetsByTypeAndCalculatesIndependentUnitCosts() {
    var prior=new HashMap<>(proposal(5,100000,"VIEWS",11));
    var current=new HashMap<>(proposal(6,120000,"VIEWS",17));
    prior.put("kpis",List.of(Map.of("type","LIKES","target",5000),Map.of("type","VIEWS","target",100000)));
    current.put("kpis",List.of(Map.of("type","VIEWS","target",120000),Map.of("type","LIKES","target",4000)));
    var facts=new NegotiationAnalysisService(report,"now").analyze(
        Map.of("previousSentProposal",prior,"lastSentProposal",current),LocalDate.of(2026,1,16));
    assertThat(facts.toString()).contains("target_LIKES","target_VIEWS","1.500","50","-20%").doesNotContain("private-");
  }

  @Test void comparesOnlyComparableTargetsAndRejectsInventedFacts() {
    var facts=analyze(20000,"VIEWS");
    assertThat(facts.toString()).contains("41,67%","16,67%","100%","6 ngày","350","600").doesNotContain("private-");
    assertThat(CommercialResponseValidator.ordered("fee,9999999",facts)).isEmpty();
    assertThat(CommercialResponseValidator.ordered(null,facts)).isEmpty();
    assertThat(analyze(0,"VIEWS")).extracting(CopilotFactDto::id).doesNotContain("efficiency");
    assertThat(analyze(20000,"LIKES")).extracting(CopilotFactDto::id).doesNotContain("efficiency");
    assertThat(analyze(10000,"VIEWS").toString()).contains("dù phí tăng");
  }

  @Test void namesOverrideCheckboxesAndCheapestLargestGroupComesFirst() {
    var question="Nếu tôi chốt Khải Minh, Khánh Vy và Ngân Beauty thì có đủ ngân sách không?";
    assertThat(CommercialIntentResolver.resolve(question)).isEqualTo("GROUP");
    var result=new CommercialSimulationService(report).simulate(question,group,List.of(a.id()),m(15),m(15),List.of(),sections);
    assertThat(result).contains("16.000.000","thiếu 1.000.000");
    var rows=sections.getLast().rows();
    assertThat(rows).hasSize(5);
    assertThat(rows.getFirst().getFirst()).contains("@kv","@nb");
    var other=creator("Khải Minh","other",1,"WAIT",null);
    assertThat(new CommercialSimulationService(report).simulate(question,List.of(a,other),List.of(),m(15),m(15),List.of(),sections)).contains("trùng");
  }

  @Test void committedFeesOnlyAffectInvitationBudgetWhenPending() {
    var signed=creator("Signed","ok",3,"DELIVERY",null);
    var pending=creator("Pending","pending",5,"SIGN_BRAND",null);
    var result=new CommercialSimulationService(report).simulate("Nếu chốt tất cả",List.of(a,signed,pending),
        List.of(a.id(),signed.id(),pending.id()),m(10),m(15),List.of(new Offer(UUID.randomUUID(),"one",m(2)),
        new Offer(UUID.randomUUID(),"two",m(2)),new Offer(UUID.randomUUID(),"three",m(4))),sections);
    assertThat(result).contains("còn 3.000.000","Nguy cơ hết hạn 1","three");
    assertThat(sections.getLast().rows()).hasSize(1);
  }

  @Test void largeSelectionsSkipSearchAndFollowUpsRetainNamedGroup() {
    var large=new ArrayList<Candidate>();
    for (int i=0;i<11;i++) large.add(creator("Person"+i,"user"+i,1,"WAIT",null));
    var result=new CommercialSimulationService(report).simulate("All creators",large,List.of(),m(10),m(10),List.of(),sections);
    assertThat(result).contains("11.000.000","thiếu 1.000.000","10 hồ sơ");
    assertThat(sections).hasSize(1);
    var adapter=new CommercialBudgetCopilotAdapter(null,null,Clock.systemUTC(), null);
    var turns=List.of(new CopilotConversationTurn("user","Nếu chốt @km và @kv thì sao?"));
    assertThat(adapter.contextualize("Còn phương án nào?",turns)).contains("@km","@kv");
    assertThat(adapter.contextualize("Nếu ký với @nb thì ảnh hưởng đến ai?",turns)).doesNotContain("@km");
    assertThat(CommercialIntentResolver.resolve("Tại sao ngân sách để mời và chốt khác nhau?")).isEqualTo("BUDGET_EXPLANATION");
  }

  @Test void priorityBoundariesAreInclusiveAndUseVietnamTime() {
    new CommercialPriorityService(report,now).summarize("Hôm nay",group,m(15),sections);
    var rows=sections.getFirst().rows();
    assertThat(rows).extracting(r->r.get(1)).containsExactly("@kv","@km","@nb");
    assertThat(rows.getFirst().getLast()).contains("07:00");
  }
}
