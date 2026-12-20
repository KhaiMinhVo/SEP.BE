package com.influencermatch.backend.copilot.adapters.commercial;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencermatch.backend.copilot.context.*;
import com.influencermatch.backend.copilot.dto.*;
import com.influencermatch.backend.cooperation.*;
import com.influencermatch.backend.creator.portal.PortalDtos.RateCardItem;
import com.influencermatch.backend.exception.ForbiddenException;
import com.influencermatch.backend.user.enums.Role;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class CreatorCommercialCopilotTest {
  final UUID user=UUID.randomUUID(),id=UUID.randomUUID();
  final AuthenticatedActor actor=new AuthenticatedActor(user,Role.CREATOR,1,
      Set.of("RESPOND_OWN_COOPERATION","VIEW_OWN_CREATOR_CLAIM","CLAIM_CREATOR_PROFILE"));
  final Clock clock=Clock.fixed(Instant.parse("2026-12-22T10:00:00Z"),ZoneOffset.UTC);
  final DealService deals=mock(DealService.class);
  final CommercialPortalReads reads=mock(CommercialPortalReads.class);
  final CommercialBudgetCopilotAdapter adapter=new CommercialBudgetCopilotAdapter(null,deals,clock,reads);

  CopilotChatResponse ask(String type,String question) {
    var ctx=adapter.resolveContext(actor,new CopilotContextRequest(null,type,id.toString(),null),
        type.startsWith("CHANNEL")?"WF-04":"WF-02","vi");
    return adapter.localAnswer("req",ctx,adapter.resolveIntent(question),question).orElseThrow();
  }

  @Test void isolation() {
    assertThatThrownBy(()->ask("DEAL","budget")).isInstanceOf(ForbiddenException.class);
    assertThatThrownBy(()->adapter.resolveContext(actor,new CopilotContextRequest(id,"CREATOR_DEAL",id.toString(),null),
        "WF-02","vi")).isInstanceOf(ForbiddenException.class);
    when(deals.portalGet(id)).thenReturn(Map.of("proposal",Map.of("fee",999999)));
    assertThat(ask("CREATOR_DEAL","Ngân sách Brand").answer()).contains("chỉ có thể");
    assertThat(ask("CREATOR_DEAL","Phí đề xuất").toString()).doesNotContain("999");
    verify(deals,times(2)).portalGet(id);
    verifyNoMoreInteractions(deals);
    verifyNoInteractions(reads);
  }

  @Test void scheduleAndRate() {
    var item=Map.of("creatorId",id.toString(),"contentType","VIDEO","quantity",2,"dueAt","2026-12-27T10:00:00Z");
    var p=Map.of("fee",new BigDecimal("6000000"),"currency","VND","deliverables",new ObjectMapper().valueToTree(List.of(item)));
    when(deals.portalGet(id)).thenReturn(Map.of("channels",List.of(Map.of("creatorId",id,"platform","TIKTOK")),"lastSentProposal",p));
    when(reads.verified(id)).thenReturn(true);
    var card=new RateCardItem("a","TIKTOK","VIDEO","Package","",3500000,1,2,List.of(),false);
    when(reads.cards(id)).thenReturn(List.of(card));
    when(reads.schedule(user)).thenReturn(List.of(new CommercialPortalReads.Due(id,"A",
        Instant.parse("2026-12-24T10:00:00Z"),3,false)));
    assertThat(ask("CREATOR_DEAL","So sánh bảng giá").answer()).contains("14,29%","1.000.000");
    assertThat(ask("CREATOR_DEAL","Trùng lịch?").answer()).contains("5 ấn phẩm","72");
    assertThat(ask("CREATOR_DEAL","Lời mời này có gì cần lưu ý?").answer()).contains("3.000.000","5");
    when(reads.cards(id)).thenReturn(List.of(card,card));
    assertThat(ask("CREATOR_DEAL","rate card").answer()).contains("Chưa có");
  }

  @Test void verifiedClaimAndMismatch() {
    when(reads.claim(user,id)).thenReturn(new CommercialPortalReads.Claim("REVOKED","QA",true,true));
    assertThat(ask("CHANNEL_CLAIM","trạng thái").answer()).contains("thu hồi","vẫn được xác minh");
    when(reads.oauth(user,1,id)).thenReturn(Optional.of(new CommercialPortalReads.OAuth("TIKTOK","READY","TARGET_MISMATCH",null)));
    assertThat(ask("CHANNEL","Tại sao?").answer()).contains("không khớp");
    verifyNoInteractions(deals);
  }

  @Test void earningsDoNotImplyPayment() {
    var offer=Map.of("kind","OFFER","currency","VND","fee",BigDecimal.TEN);
    var records=List.<Map<String,Object>>of(
        Map.of("lastSentProposal",offer,"agreedFee",new BigDecimal("1500000"),"collaborationId",id),
        Map.of("lastSentProposal",offer,"status","CANCELLED"),
        Map.of("lastSentProposal",offer));
    when(deals.portalList()).thenReturn(records);
    var ctx=adapter.resolveContext(actor,new CopilotContextRequest(null,"CREATOR_OFFERS",null,null),"WF-02","vi");
    var response=adapter.localAnswer("r",ctx,adapter.resolveIntent("Thu nhập"),"Thu nhập").orElseThrow();
    assertThat(response.answer()).contains("1.500.000","Chưa có dữ liệu");
    assertThat(response.sections().getFirst().rows().get(2).get(1)).isEqualTo("10 ₫");
  }

  @Test void unsignedFinalCopy() {
    when(reads.collaboration(user,id)).thenReturn(Map.of("collaborationId",id,"econtractInvitation",true,"contractStatus","WAITING_CREATOR"));
    when(reads.signing(id)).thenReturn(Optional.of(new CommercialReadService.Signing(true,true,false,"SIGNING",true)));
    assertThat(ask("COLLABORATION","Ai ký?").answer()).contains("chờ lưu bản cuối");
  }
}
