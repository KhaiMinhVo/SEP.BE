package com.influencermatch.backend.copilot.adapters.commercial;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import com.influencermatch.backend.cooperation.*;
import com.influencermatch.backend.copilot.context.*;
import com.influencermatch.backend.copilot.dto.*;
import com.influencermatch.backend.copilot.core.CopilotDomain;
import com.influencermatch.backend.user.enums.Role;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CommercialCopilotTest {
  final UUID campaign=UUID.randomUUID(), id=UUID.randomUUID(), collaboration=UUID.randomUUID();
  final DealService deals=mock(DealService.class);
  final CommercialReadService reads=mock(CommercialReadService.class);
  final Map<String,Object> deal=new HashMap<>();
  final Map<String,Object> budget=new HashMap<>();

  @BeforeEach void setup() {
    budget.put("status","AVAILABLE");
    budget.put("currency","VND");
    budget.put("remainingBudget",BigDecimal.valueOf(11000000));
    budget.put("availableToInvite",BigDecimal.valueOf(18000000));
    deal.put("status","NEGOTIATING");
    deal.put("lastSentProposal",Map.of("fee",BigDecimal.valueOf(7000000),"kind","COUNTEROFFER","revision",3));
    when(deals.budget(campaign)).thenReturn(budget);
    when(deals.get(campaign,id)).thenReturn(deal);
  }

  CopilotChatResponse ask(String q) {
    var actor=new AuthenticatedActor(UUID.randomUUID(),Role.BRAND,1,Set.of("MANAGE_OWN_RELATIONSHIP","MANAGE_OWN_COLLABORATION"));
    var ctx=new AuthorizedCopilotContext("test",CopilotDomain.COMMERCIAL,"WF-02",campaign,"DEAL",id.toString(),null,"vi",actor);
    return new CommercialReport(ctx,deals,reads,Clock.systemUTC()).answer("r",CommercialIntentResolver.resolve(q),q);
  }

  @ParameterizedTest @ValueSource(strings={"8 triệu","8.000.000","8000000","8 million","8,000,000"})
  void localizedAmount(String money) {
    assertThat(ask("Nếu chấp nhận mức phí "+money+" thì còn bao nhiêu?").sections().toString()).contains("3.000.000 ₫");
  }

  @Test void budgetBoundariesAndMissingData() {
    assertThat(ask("Tôi có đủ ngân sách để chốt không?").sections().toString()).contains("4.000.000 ₫");
    assertThat(ask("Nếu phí 11 triệu?").answer()).contains("Đủ ngân sách");
    assertThat(ask("Nếu phí 12 triệu?").sections().toString()).contains("1.000.000 ₫","Vượt");
    assertThat(ask("Gửi lời mời 12 triệu?").sections().toString()).contains("6.000.000 ₫");
    assertThat(ask("Nếu phí 7 triệu hay 8 triệu?").answer()).contains("cụ thể");
    budget.put("remainingBudget",BigDecimal.ZERO);
    assertThat(ask("Nếu phí 7 triệu?").answer()).contains("0 ₫");
    budget.remove("remainingBudget");
    assertThat(ask("Nếu phí 7 triệu?").answer()).contains("Chưa đủ dữ liệu");
    assertThat(ask("Xin chào").sections()).isEmpty();
  }

  @Test void eachInvitationIndependentlyAndNoDoubleCounting() {
    budget.put("availableToInvite",BigDecimal.valueOf(10000000));
    when(reads.activeOffers(campaign)).thenReturn(List.of(
        new CommercialReadService.Offer(UUID.randomUUID(),"A",BigDecimal.valueOf(2000000)),
        new CommercialReadService.Offer(UUID.randomUUID(),"B",BigDecimal.valueOf(2000000)),
        new CommercialReadService.Offer(UUID.randomUUID(),"C",BigDecimal.valueOf(4000000))));
    String question="Những lời mời nào có nguy cơ hết hạn?";
    var rows=ask(question).sections().getFirst().rows();
    assertThat(rows).extracting(r->r.getLast()).containsExactly("Trong ngân sách","Trong ngân sách","Nguy cơ hết hạn");
    deal.put("collaborationId",collaboration);
    deal.put("agreedFee",BigDecimal.valueOf(7000000));
    when(reads.pending(campaign,collaboration)).thenReturn(true,false);
    assertThat(ask(question).answer()).contains("3.000.000");
    assertThat(ask(question).answer()).contains("10.000.000");
  }

  @Test void signingRequiresBothSignaturesAndFinalFile() {
    deal.put("status","CONFIRMED");
    deal.put("collaborationId",collaboration);
    deal.put("econtractInvitation",true);
    when(reads.signing(campaign,collaboration))
        .thenReturn(Optional.of(new CommercialReadService.Signing(true,false,false,"SIGNING",true)))
        .thenReturn(Optional.of(new CommercialReadService.Signing(true,true,false,"COMPLETED",true)))
        .thenReturn(Optional.of(new CommercialReadService.Signing(true,true,true,"COMPLETED",true)));
    assertThat(ask("Hợp đồng này đang chờ ai ký?").answer()).contains("nhà sáng tạo");
    assertThat(ask("Tại sao chưa thể bàn giao?").answer()).contains("chờ lưu");
    assertThat(ask("Who needs to sign next?").answer()).contains("Đã có bản ký cuối");
  }
  @Test void focusedChangesFollowPublishedProposals() {
    var first=Map.of("kind","OFFER","revision",1,"sentAt","one","fee",6000000,"kpiType","VIEWS","kpiTarget",10000);
    var second=Map.of("kind","COUNTEROFFER","revision",2,"sentAt","two","fee",7000000,"kpiType","VIEWS","kpiTarget",20000);
    deal.put("brandResponseCount",1);
    deal.put("creatorResponseCount",2);
    when(deals.history(campaign,id)).thenReturn(Map.of("proposals",List.of(first,second,Map.of("fee",999))));
    assertThat(ask("Creator này đề xuất bao nhiêu?").answer()).contains("7.000.000").doesNotContain("999");
    assertThat(ask("Creator tăng phí bao nhiêu?").answer()).contains("1.000.000","16,67%").doesNotContain("KPI");
    assertThat(ask("KPI thay đổi thế nào?").answer()).contains("100%").doesNotContain("₫");
    assertThat(ask("Creator vừa thay đổi những gì?").answer()).contains("16,67%","100%");
    assertThat(ask("Thương lượng bao nhiêu lần?").answer()).contains("3 lượt","1 lượt","2 lượt");
    var adapter=new CommercialBudgetCopilotAdapter(reads,deals,Clock.systemUTC(), null);
    String follow=adapter.contextualize("Tăng bao nhiêu so với trước?",List.of(
        new CopilotConversationTurn("user","Creator này đề xuất bao nhiêu?"),
        new CopilotConversationTurn("assistant","999")));
    assertThat(ask(follow).answer()).contains("16,67%").doesNotContain("KPI","999");
    assertThat(ask("Vậy nếu đồng ý thì còn bao nhiêu?").answer()).contains("4.000.000");
    assertThat(ask("Nếu chốt 7 triệu thì còn bao nhiêu?").answer()).contains("4.000.000");
    assertThat(ask("Ai chưa ký hợp đồng?").answer()).contains("Chưa chốt");
  }
}
