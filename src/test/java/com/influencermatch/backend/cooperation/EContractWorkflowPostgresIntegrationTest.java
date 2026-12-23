package com.influencermatch.backend.cooperation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.influencermatch.backend.contract.ContractStorageService;
import com.influencermatch.backend.creator.enums.CreatorSourceType;
import com.influencermatch.backend.creator.model.Creator;
import com.influencermatch.backend.creator.model.CreatorMaster;
import com.influencermatch.backend.user.enums.Role;
import com.influencermatch.backend.user.model.User;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties={"ECONTRACT_REDIRECT_ENABLED=true","ECONTRACT_WEBHOOK_SECRET=integration-test-only",
    "CONTRACT_OTP_HMAC_KEY=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="})
class EContractWorkflowPostgresIntegrationTest extends ExecutionScenarioSupport {
  @Override boolean confirmImmediately() { return false; }
  @org.springframework.beans.factory.annotation.Autowired EContractCompletionMail completionMail;
  @MockBean com.influencermatch.backend.auth.service.VerificationEmailSender mail;
  @MockBean EContractClient provider;
  @MockBean CollaborationVideoStorage storage;
  @Autowired ContractStorageService pdf;
  @Autowired DealStore store;

  @Test
  void changedOffersArePublishedAtomicallyAndCounterCanBeAccepted() throws Exception {
    when(provider.enabled()).thenReturn(true);
    String path = "/campaigns/"+campaign+"/deals/"+deal;
    String portal = "/creators/portal/cooperation-deals/"+deal;
    request(brand,path+"/invitations",Map.of("expectedRevision",2,"deliveryMethod","PORTAL_ONLY"),200);
    var terms = new HashMap<String,Object>();
    terms.put("expectedRevision",2);
    terms.put("currency","VND");
    terms.put("fee",11000);
    terms.put("terms","New terms");
    terms.put("deliverables",call(owner,get(portal),null,200).path("data").path("proposal").path("deliverables"));
    request(owner,portal+"/counteroffers",terms,200);
    terms.put("expectedRevision",3);
    terms.put("fee",10500);
    request(brand,path+"/proposals",terms,409);
    request(brand,path+"/proposals/prepare-signature",terms,409);
    var body = Map.of("proposal",terms,"deliveryMethod","PORTAL_ONLY");
    request(brand,path+"/proposals/send",body,200,"send-once");
    request(brand,path+"/proposals/send",body,200,"send-once");
    request(owner,portal+"/accept",Map.of("expectedRevision",2),409);
    terms.put("expectedRevision",4);
    terms.put("kpis",List.of(Map.of("type","VIEWS","target",8000), Map.of("type","LIKES","target",500)));
    request(owner,portal+"/counteroffers",terms,200);
    var current = call(owner,get(portal),null,200).path("data");
    assertThat(current.path("brandResponseCount").asInt()).isOne();
    assertThat(current.path("creatorResponseCount").asInt()).isEqualTo(2);
    assertThat(current.path("previousSentProposal").path("fee").asInt()).isEqualTo(10500);
    var accepted = request(brand,path+"/accept-counteroffer",Map.of("expectedRevision",5),200);
    assertThat(accepted.path("status").asText()).isEqualTo("CONFIRMED");
    assertThat(accepted.path("creatorResponseCount").asInt()).isEqualTo(2);
    assertThat(jdbc.queryForObject("select jsonb_array_length(committed_kpis) from collaboration where id=?",
        Integer.class, UUID.fromString(accepted.path("collaborationId").asText()))).isEqualTo(2);
  }

  private JsonNode askAboutContract(UUID collaboration, String question) throws Exception {
    return call(brand,post("/copilot/chat"),Map.of("requestId",UUID.randomUUID(),"domain","COMMERCIAL",
        "workflow","WF-02","context",Map.of("campaignId",campaign,"entityType","COLLABORATION","entityId",collaboration),
        "locale","vi","question",question),200).path("data");
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = {true,false})
  void confirmsBeforeSigningAndRequiresTheCurrentPdfAndBothSignatures(boolean otpRequired) throws Exception {
    when(provider.enabled()).thenReturn(true);
    when(provider.template()).thenReturn("sys_test");
    UUID signedKey = UUID.randomUUID();
    when(storage.storeContractPdf(any())).thenReturn(UUID.randomUUID(), signedKey);
    String dealPath="/campaigns/"+campaign+"/deals/"+deal;
    String creatorPath="/creators/portal/cooperation-deals/"+deal;
    jdbc.update("update campaign set total_budget=16000,creator_mode='MULTI',target_creator_count=4 where id=?",campaign);
    var high = invitation(8000, "MANUAL_LINK", true);
    var firstLow = invitation(4000, "PORTAL_ONLY", false);
    var secondLow = invitation(4000, "PORTAL_ONLY", false);
    var link = call(brand,get("/cooperation-invitations/"+high.invitationId()+"/manual-link"),null,200)
        .path("data").path("link").asText();
    var token = link.substring(link.lastIndexOf("token=") + "token=".length());
    call(null,get("/cooperation-invitations/preview").param("token",token),null,200);
    request(brand,dealPath+"/invitations",Map.of("expectedRevision",2,"deliveryMethod","PORTAL_ONLY"),200);
    assertThat(budget().path("availableToInvite").asInt()).isEqualTo(16000);
    jdbc.update("update campaign set total_budget=9999 where id=?",campaign);
    request(owner,creatorPath+"/accept",Map.of("expectedRevision",2),409);
    jdbc.update("update campaign set total_budget=16000 where id=?",campaign);
    var accepted=request(owner,creatorPath+"/accept",Map.of("expectedRevision",2),200);
    UUID id=UUID.fromString(accepted.path("collaborationId").asText());
    assertThat(request(owner,creatorPath+"/accept",Map.of("expectedRevision",2),200).path("collaborationId")).isEqualTo(accepted.path("collaborationId"));
    assertThat(jdbc.queryForObject("select count(*) from collaboration where campaign_id=?",Integer.class,campaign)).isEqualTo(1);
    assertThat(budget().path("availableToInvite").asInt()).isEqualTo(16000);
    assertThat(budget().path("pendingSignatureBudget").asInt()).isEqualTo(10000);
    request(high.creator(),high.creatorPath()+"/accept",Map.of("expectedRevision",high.revision()),409);
    assertThat(invitationState(high)).isEqualTo("PENDING");
    request(brand,dealPath+"/start",Map.of("expectedRevision",3),409);

    String path="/collaborations/"+id+"/econtract";
    call(account(Role.CREATOR),get(path),null,404);
    assertThat(call(brand,get(path),null,200).path("data").path("missingParties").toString()).isEqualTo("[\"BRAND\",\"CREATOR\"]");
    call(owner,put(path+"/party"),Map.of("revision",1,"fields",Map.of("client_name","Other Brand")),400);
    var brandFields=Map.of("client_name","Brand test","client_address","Đà Nẵng","client_tax_code","0000000001",
        "client_rep","Đại diện Brand","client_rep_title","Giám đốc","sign_place","Đà Nẵng");
    assertThat(call(brand,put(path+"/party"),Map.of("revision",1,"fields",brandFields),200)
        .path("data").path("missingParties").toString()).isEqualTo("[\"CREATOR\"]");
    var creatorFields=new HashMap<>(Map.of("contractor_name","Creator test","contractor_birth_date","2000-01-01",
        "contractor_id_no","000000000001","contractor_id_issue","2024 / Đà Nẵng","contractor_address","Đà Nẵng",
        "contractor_bank_account","Test Bank - 000001 - Creator test","contractor_tax_code","000000000001"));
    call(owner,put(path+"/party"),Map.of("revision",2,"fields",creatorFields),200);

    String firstRemote = UUID.randomUUID().toString(), secondRemote = UUID.randomUUID().toString();
    when(provider.post(eq("/contracts/send"),any(),anyString())).thenReturn(
        json.createObjectNode().put("id",firstRemote), json.createObjectNode().put("id",secondRemote));
    var draft=json.readTree("{\"processingStatus\":\"ready\",\"status\":\"draft\"}");
    when(provider.get("/contracts/{id}",firstRemote)).thenReturn(draft);
    when(provider.get("/contracts/{id}",secondRemote)).thenReturn(draft);
    byte[] original=pdf.render("Bản hợp đồng",List.of("Thông tin demo"));
    when(provider.pdf(firstRemote,false)).thenReturn(original);
    when(provider.pdf(secondRemote,false)).thenReturn(original);
    var attempt=request(brand,path+"/draft",Map.of("revision",3),200).path("attemptId").asText();
    request(brand,path+"/refresh",null,200);
    var payload = json.readTree(jdbc.queryForObject(
        "select (provider_data->'payload')::text from cooperation_econtract_attempt where id=?",
        String.class, UUID.fromString(attempt)));
    assertThat(payload.path("templateId").asText()).isEqualTo("sys_test");
    assertThat(payload.path("redirectUrl").asText()).contains("/contracts/return/");
    var variables = payload.path("templateValues");
    assertThat(variables.size()).isEqualTo(29);
    for (String name : List.of("client_name","client_address","client_tax_code","client_rep",
        "client_rep_title","sign_place","contractor_name","contractor_birth_date","contractor_id_no",
        "contractor_id_issue","contractor_address","contractor_bank_account","contractor_tax_code",
        "contract_no","sign_date","client_phone","contractor_phone","services","deliverables",
        "start_date","end_date","revision_rounds","fee_amount","fee_in_words","fee_basis",
        "payment_terms","ip_terms","dispute_forum","copies"))
      assertThat(variables.path(name).isTextual()).as(name).isTrue();
    preview(path,attempt);
    creatorFields.put("contractor_address","Hà Nội");
    call(owner,put("/me/contract-profile"),creatorFields,200);
    assertThat(call(brand,get(path),null,200).path("data").path("draftNeedsRefresh").asBoolean()).isTrue();
    request(brand,path+"/submit",Map.of("revision",3,"attemptId",attempt),409);

    var next=request(brand,path+"/draft",Map.of("revision",3),200).path("attemptId").asText();
    assertThat(next).isNotEqualTo(attempt);
    request(brand,path+"/refresh",null,200);
    preview(path,next);
    if (!otpRequired) jdbc.update("update cooperation_econtract_attempt set otp_required=false where id=?",UUID.fromString(next));
    request(brand,path+"/submit",Map.of("revision",3,"attemptId",next),200);
    call(owner,put(path+"/party"),Map.of("revision",3,"fields",creatorFields),409);
    request(owner,path+"/signing-link",null,409);
    when(provider.get("/contracts/{id}",secondRemote)).thenReturn(json.createObjectNode().put("status","in_signing"));
    var listed = json.createObjectNode();
    var brandSigner = listed.putArray("data").addObject().put("status","signed");
    brandSigner.putObject("externalSigner").put("email",brand.getEmail());
    when(provider.get("/contracts/{id}/signers",secondRemote)).thenReturn(listed);
    var released = request(brand,path+"/refresh",null,200);
    var capture = org.mockito.ArgumentCaptor.forClass(String.class);
    if (otpRequired) {
      assertThat(released.path("released").asBoolean()).isFalse();
      assertThat(released.path("otpRequired").asBoolean()).isTrue();
      String otpAttempt = next;
      assertThat(askAboutContract(id,"Tôi ký rồi sao chưa hoàn tất?").path("answer").asText()).contains("OTP");
      verify(mail).sendSignatureCode(eq(brand.getEmail()),capture.capture(),anyString(),anyString(),anyString(),anyString());
      String firstCode = capture.getValue();
      var wrong = Map.of("attemptId",otpAttempt,"code",firstCode.equals("111111")?"222222":"111111");
      request(owner,path+"/signing-link",null,409);
      request(brand,path+"/release",null,409);
      request(owner,path+"/otp/verify",wrong,409);
      request(brand,path+"/otp/verify",Map.of("attemptId",UUID.randomUUID(),"code","123456"),409);
      for (int j=4;j>=0;j--) {
        var bad = request(brand,path+"/otp/verify",wrong,j==0 ? 429 : 422);
        assertThat(bad.path("remainingAttempts").asInt(-1)).isEqualTo(j);
        assertThat(bad.path("released").asBoolean()).isFalse();
      }
      var locked = request(brand,path+"/otp/send",Map.of("attemptId",otpAttempt),200);
      assertThat(locked.path("otpStatus").asText()).isEqualTo("LOCKED");
      jdbc.update("update cooperation_econtract_otp set locked_until=now()-interval '1 minute',otp_sent_at=now()-interval '16 minutes',otp_expires_at=now()-interval '11 minutes' where attempt_id=?",UUID.fromString(otpAttempt));
      var expired = request(brand,path+"/otp/verify",Map.of("attemptId",otpAttempt,"code",firstCode),422);
      assertThat(expired.path("otpStatus").asText()).isEqualTo("EXPIRED");
      request(brand,path+"/otp/send",Map.of("attemptId",otpAttempt),200);
      verify(mail,times(2)).sendSignatureCode(eq(brand.getEmail()),capture.capture(),anyString(),anyString(),anyString(),anyString());
      var valid = Map.of("attemptId",otpAttempt,"code",capture.getValue());
      if (!firstCode.equals(capture.getValue())) request(brand,path+"/otp/verify",Map.of("attemptId",otpAttempt,"code",firstCode),422);
      jdbc.update("""
          update cooperation_econtract_otp set otp_sent_at=now()-interval '2 minutes',
          send_history=array(select now()-n*interval '2 minutes' from generate_series(5,1,-1) n)
          where attempt_id=?
          """,UUID.fromString(otpAttempt));
      // Rolling rate limit also applies to manual resends.
      var limited = request(brand,path+"/otp/send",Map.of("attemptId",otpAttempt),200);
      assertThat(java.time.Instant.parse(limited.path("resendAvailableAt").asText()))
          .isAfter(java.time.Instant.parse(limited.path("serverTime").asText()).plusSeconds(900));
      verify(mail,times(2)).sendSignatureCode(eq(brand.getEmail()),anyString(),anyString(),anyString(),anyString(),anyString());
      released = request(brand,path+"/otp/verify",valid,200);
      assertThat(released.path("brandOtpVerified").asBoolean()).isTrue();
      request(brand,path+"/otp/verify",valid,409);
    } else verify(mail,never()).sendSignatureCode(anyString(),anyString(),anyString(),anyString(),anyString(),anyString());
    assertThat(released.path("brandSigned").asBoolean()).isTrue();
    assertThat(released.path("released").asBoolean()).isTrue();
    var previewRisk=askAboutContract(id,"Những lời mời nào có nguy cơ hết hạn?");
    assertThat(previewRisk.path("answer").asText()).contains("6.000");
    assertThat(previewRisk.path("sections").get(0).path("rows").size()).isEqualTo(3);
    assertThat(previewRisk.toString()).containsOnlyOnce("Nguy cơ hết hạn");
    var signingReport=askAboutContract(id,"Hợp đồng này đang chờ ai ký?");
    assertThat(signingReport.path("answer").asText()).contains("nhà sáng tạo");
    assertThat(signingReport.toString()).doesNotContain("client_name","client_tax_code",brand.getEmail());
    assertThat(invitationState(high)).isEqualTo("PENDING");
    request(brand,path+"/refresh",null,200);
    assertThat(jdbc.queryForObject("select count(*) from notification where entity_id=? and type='COOPERATION_CONTRACT_READY'",
        Integer.class,deal)).isEqualTo(1);
    call(owner,get("/collaborations/"+id),null,403);
    call(brand,get("/collaborations/"+id),null,200);
    creatorFields.put("contractor_address","Huế");
    call(owner,put("/me/contract-profile"),creatorFields,200);
    assertThat(call(brand,get(path),null,200).path("data").path("draftNeedsRefresh").asBoolean()).isFalse();
    assertThat(jdbc.queryForObject("select creator_fields->>'contractor_address' from cooperation_econtract where collaboration_id=?",
        String.class,id)).isEqualTo("Hà Nội");

    var links=json.createObjectNode();
    links.putArray("data")
        .addObject().put("email",brand.getEmail()).put("signingUrl","https://econtract.online/sign/brand");
    ((com.fasterxml.jackson.databind.node.ArrayNode)links.get("data")).addObject()
        .put("email",owner.getEmail()).put("signingUrl","https://econtract.online/sign/creator");
    when(provider.post(eq("/contracts/{id}/signing-links"),any(),anyString(),eq(secondRemote))).thenReturn(links);
    assertThat(request(owner,path+"/signing-link",null,200).path("url").asText()).endsWith("/creator");
    when(provider.get("/contracts/{id}",secondRemote)).thenReturn(remote("completed","signed","signed"));
    if (otpRequired) {
      String otpAttempt = next;
      String early=json.writeValueAsString(Map.of("id", UUID.randomUUID(), "event","contract.completed", "data",Map.of("contractId",secondRemote)));
      submitCompletionEvent(early);
      submitCompletionEvent(early);
      var pending = request(brand,path+"/refresh",null,200);
      assertThat(pending.hasNonNull("maskedEmail")).isFalse();
      assertThat(pending.path("finalReady").asBoolean()).isFalse();
      verify(provider,never()).pdf(secondRemote,true);
      verify(mail).sendSignatureCode(eq(owner.getEmail()),capture.capture(),anyString(),anyString(),anyString(),anyString());
      assertThat(askAboutContract(id,"Cả hai ký rồi sao chưa bàn giao được?").path("answer").asText()).contains("OTP");
      var invalidCreator = Map.of("attemptId",otpAttempt,"code",capture.getValue().equals("111111") ? "222222" : "111111");
      request(owner,path+"/otp/verify",invalidCreator,422);
      verify(provider,never()).pdf(secondRemote,true);
      var creatorCode = Map.of("attemptId",otpAttempt,"code",capture.getValue());
      var verified = request(owner,path+"/otp/verify",creatorCode,200);
      request(owner,path+"/otp/verify",creatorCode,409);
      assertThat(verified.path("creatorOtpVerified").asBoolean()).isTrue();
    }
    completionMail.dispatch();
    verify(mail,never()).sendSignedContract(anyString(),any());
    byte[] signed=pdf.render("Hợp đồng đã ký",List.of("Bản demo"));
    when(storage.readContractPdf(signedKey)).thenReturn(signed);
    when(provider.pdf(secondRemote,true)).thenReturn(signed);
    when(provider.get("/contracts/{id}/audit-trail",secondRemote))
        .thenReturn(json.createObjectNode().put("documentSha256","wrong-hash"),
            json.createObjectNode().put("documentSha256",ContractStorageService.hash(signed)));

    String event=json.writeValueAsString(Map.of("id", UUID.randomUUID(), "event","contract.completed", "data",Map.of("contractId",secondRemote)));
    mvc.perform(post("/webhooks/econtract").contentType("application/json").content(event)
        .header("X-Econtract-Signature","invalid")).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
    mvc.perform(post("/webhooks/econtract").contentType("application/json").content(event)
        .header("X-Econtract-Signature",signature(event))).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isServiceUnavailable());
    assertThat(invitationState(high)).isEqualTo("PENDING");
    assertThat(budget().path("availableToInvite").asInt()).isEqualTo(16000);
    request(brand,dealPath+"/start",Map.of("expectedRevision",3),409);
    try (var pool = Executors.newFixedThreadPool(3)) {
      var work = List.<Callable<Void>>of(
          () -> { submitCompletionEvent(event); return null; },
          () -> { request(brand,path+"/refresh",null,200); return null; },
          () -> {
            request(high.creator(),high.creatorPath()+"/accept",Map.of("expectedRevision",high.revision()),409);
            return null;
          });
      for (var result : pool.invokeAll(work,30,TimeUnit.SECONDS)) result.get();
    }
    submitCompletionEvent(event);
    assertThat(jdbc.queryForObject("select count(*) from collaboration_contract where collaboration_id=?",Integer.class,id)).isEqualTo(1);
    assertThat(budget().path("availableToInvite").asInt()).isEqualTo(6000);
    assertThat(budget().path("signedOrRecordedBudget").asInt()).isEqualTo(10000);
    assertThat(askAboutContract(id,"Hợp đồng này đang chờ ai ký?").path("answer").asText()).contains("bản ký cuối");
    assertThat(askAboutContract(id,"Lời mời nào có nguy cơ hết hạn?").path("answer").asText()).contains("6.000");
    assertThat(invitationState(high)).isEqualTo("EXPIRED");
    assertThat(invitationState(firstLow)).isEqualTo("PENDING");
    assertThat(invitationState(secondLow)).isEqualTo("PENDING");
    assertThat(jdbc.queryForObject("select status from cooperation_email_job where invitation_id=?",String.class,
        high.invitationId())).isEqualTo("CANCELLED");
    assertThat(call(null,get("/cooperation-invitations/preview").param("token",token),null,409).path("code").asText())
        .isEqualTo("INVITATION_BUDGET_EXPIRED");
    assertThat(call(high.creator(),get(high.creatorPath()),null,200).path("data").path("invitationExpirationReason").asText())
        .isEqualTo("BUDGET_EXCEEDED");
    assertThat(call(high.creator(),post(high.creatorPath()+"/decline"),Map.of("expectedRevision",high.revision()),409)
        .path("code").asText()).isEqualTo("INVITATION_BUDGET_EXPIRED");
    for (int i=0;i<3;i++) completionMail.dispatch();
    for (var signer : List.of(brand, owner)) {
      verify(mail,times(otpRequired ? 1 : 0)).sendSignedContract(eq(signer.getEmail()),eq(signed));
      mvc.perform(get(path + "/document").header("Authorization", "Bearer " + jwt.generateToken(signer)))
          .andExpect(status().isOk())
          .andExpect(content().contentType("application/pdf"))
          .andExpect(content().bytes(signed));
    }
    call(owner,get("/collaborations/"+id),null,200);
    request(brand,dealPath+"/cancel",Map.of("expectedRevision",3,"reason","Test cancellation"),409);
    UUID contractId = jdbc.queryForObject("select id from collaboration_contract where collaboration_id=?", UUID.class, id);
    request(brand, "/collaborations/"+id+"/contracts/"+contractId+"/termination",
        Map.of("expectedVersion",1,"reason","Test contract termination"),409);
    request(brand,dealPath+"/start",Map.of("expectedRevision",3),200);
  }

  @Test
  void rejectsExactlyOnceAndReleasesTheCampaignCommitment() throws Exception {
    when(provider.enabled()).thenReturn(true);
    String dealPath = "/campaigns/" + campaign + "/deals/" + deal;
    request(brand,dealPath+"/invitations",Map.of("expectedRevision",2,"deliveryMethod","PORTAL_ONLY"),200);
    UUID id = UUID.fromString(request(owner,"/creators/portal/cooperation-deals/"+deal+"/accept",
        Map.of("expectedRevision",2),200).path("collaborationId").asText());
    String path = "/collaborations/" + id + "/econtract";
    UUID attempt = UUID.randomUUID();
    jdbc.update("""
        insert into cooperation_econtract_attempt(id,collaboration_id,revision,state,provider_id,provider_data,released)
        values(?,?,1,'SIGNING','remote-decline','{"brandSigned":true}'::jsonb,true)
        """,attempt,id);
    jdbc.update("update cooperation_econtract set current_attempt=? where collaboration_id=?",attempt,id);
    when(provider.get("/contracts/{id}","remote-decline")).thenReturn(json.createObjectNode().put("status","in_signing"));
    request(brand,path+"/decline",null,403);
    assertThat(request(owner,path+"/decline",null,200).path("state").asText()).isEqualTo("DECLINED");
    assertThat(request(owner,path+"/decline",null,200).path("state").asText()).isEqualTo("DECLINED");
    verify(provider,times(1)).post(eq("/contracts/{id}/void"),any(),anyString(),eq("remote-decline"));
    assertThat(jdbc.queryForObject("select count(*) from collaboration where id=? and status<>'CANCELLED'",Integer.class,id)).isZero();
    assertThat(jdbc.queryForObject("select count(*) from notification where entity_id=? and type='COOPERATION_CONTRACT_DECLINED'",
        Integer.class,deal)).isEqualTo(1);
  }

  private void preview(String path,String attempt) throws Exception {
    mvc.perform(get(path+"/draft/"+attempt+"/file").header("Authorization","Bearer "+jwt.generateToken(brand)))
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
  }

  private void submitCompletionEvent(String event) throws Exception {
    mvc.perform(post("/webhooks/econtract").contentType("application/json").content(event)
        .header("X-Econtract-Signature",signature(event))).andExpect(status().isNoContent());
  }

  private record Invite(User creator, String creatorPath, UUID invitationId, int revision) {}

  private JsonNode budget() throws Exception {
    return call(brand,get("/campaigns/"+campaign+"/cooperation-budget"),null,200).path("data");
  }

  private String invitationState(Invite invite) {
    return jdbc.queryForObject("select status from cooperation_invitation where id=?",String.class,invite.invitationId());
  }

  private Invite invitation(int fee, String deliveryMethod, boolean checkBudgetBoundary) throws Exception {
    var creator = account(Role.CREATOR);
    var master = masters.saveAndFlush(CreatorMaster.builder().user(creator).canonicalName("Creator").build());
    var channel = creators.saveAndFlush(Creator.builder().platform("TIKTOK").externalId(UUID.randomUUID().toString())
        .userName("test"+UUID.randomUUID().toString().replace("-", "")).master(master)
        .sourceType(CreatorSourceType.AUTHORIZED).authorizedAt(LocalDateTime.now()).build()).getId();
    verifyChannel(channel,creator.getId(),"TIKTOK_OAUTH_SANDBOX");
    evaluatedShortlist(brand,campaign,List.of(channel));
    var campaignPath = "/campaigns/"+campaign;
    var relationship = call(brand,post(campaignPath+"/relationships"),Map.of("creatorId",channel),200).path("data").path("id").asText();
    var id = request(brand,campaignPath+"/deals",Map.of("relationshipIds",List.of(relationship)),200).path("id").asText();
    var path = campaignPath+"/deals/"+id;
    var units = List.of(Map.of("creatorId",channel,"contentType","Video","quantity",1,"dueAt","2027-01-01T00:00:00Z",
        "acceptanceChecklist",List.of("Brand safe"),"maxRevisionRounds",1));
    int revision = 1;
    if (checkBudgetBoundary) {
      request(brand,path+"/proposals",Map.of("expectedRevision",revision,"fee",16001,"currency","VND","terms","Terms","deliverables",units),200);
      request(brand,path+"/invitations",Map.of("expectedRevision",++revision,"deliveryMethod",deliveryMethod),409);
      request(brand,path+"/proposals",Map.of("expectedRevision",revision,"fee",16000,"currency","VND","terms","Terms","deliverables",units),200);
      request(brand,path+"/invitations",Map.of("expectedRevision",++revision,"deliveryMethod",deliveryMethod),200);
    }
    if (checkBudgetBoundary) {
      var excessive = Map.of("expectedRevision",revision,"fee",16001,"currency","VND","terms","Terms","deliverables",units);
      request(brand,path+"/proposals/send",Map.of("proposal",excessive,"deliveryMethod",deliveryMethod),409);
      assertThat(jdbc.queryForObject("select count(*) from cooperation_invitation where deal_id=? and status='PENDING'",
          Integer.class,UUID.fromString(id))).isOne();
    }
    var proposal = Map.of("expectedRevision",revision,"fee",fee,"currency","VND","terms","Terms","deliverables",units);
    var response = request(brand,path+"/proposals/send",Map.of("proposal",proposal,"deliveryMethod",deliveryMethod),200).path("delivery");
    revision++;
    return new Invite(creator,"/creators/portal/cooperation-deals/"+id,UUID.fromString(response.path("invitationId").asText()),revision);
  }

  private JsonNode remote(String status,String brandStatus,String creatorStatus) {
    var result=json.createObjectNode().put("status",status).put("processingStatus","ready");
    var signers=result.putArray("signers");
    signers.addObject().put("email",brand.getEmail()).put("status",brandStatus);
    signers.addObject().put("email",owner.getEmail()).put("status",creatorStatus);
    return result;
  }

  private String signature(String event) throws Exception {
    String time=Long.toString(store.now().getEpochSecond());
    Mac mac=Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec("integration-test-only".getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
    return "t="+time+",v1="+HexFormat.of().formatHex(mac.doFinal((time+"."+event).getBytes(StandardCharsets.UTF_8)));
  }
}
