package com.influencermatch.backend.cooperation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.influencermatch.backend.contract.ContractStorageService;
import com.influencermatch.backend.user.enums.Role;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties="ECONTRACT_WEBHOOK_SECRET=integration-test-only")
class EContractWorkflowPostgresIntegrationTest extends ExecutionScenarioSupport {
  @Override boolean confirmImmediately() { return false; }
  @MockBean EContractClient provider;
  @MockBean CollaborationVideoStorage storage;
  @Autowired ContractStorageService pdf;
  @Autowired DealStore store;

  @Test
  void confirmsBeforeSigningAndRequiresTheCurrentPdfAndBothSignatures() throws Exception {
    when(provider.enabled()).thenReturn(true);
    when(provider.template()).thenReturn("sys_test");
    UUID signedKey = UUID.randomUUID();
    when(storage.storeContractPdf(any())).thenReturn(UUID.randomUUID(), signedKey);
    String dealPath="/campaigns/"+campaign+"/deals/"+deal;
    String creatorPath="/creators/portal/cooperation-deals/"+deal;
    request(brand,dealPath+"/invitations",Map.of("expectedRevision",2,"deliveryMethod","PORTAL_ONLY"),200);
    jdbc.update("update campaign set total_budget=9999 where id=?",campaign);
    request(owner,creatorPath+"/accept",Map.of("expectedRevision",2),409);
    jdbc.update("update campaign set total_budget=10000 where id=?",campaign);
    var accepted=request(owner,creatorPath+"/accept",Map.of("expectedRevision",2),200);
    UUID id=UUID.fromString(accepted.path("collaborationId").asText());
    assertThat(request(owner,creatorPath+"/accept",Map.of("expectedRevision",2),200).path("collaborationId")).isEqualTo(accepted.path("collaborationId"));
    assertThat(jdbc.queryForObject("select count(*) from collaboration where campaign_id=?",Integer.class,campaign)).isEqualTo(1);
    request(brand,dealPath+"/start",Map.of("expectedRevision",3),409);

    String path="/collaborations/"+id+"/econtract";
    call(account(Role.CREATOR),get(path),null,404);
    assertThat(call(brand,get(path),null,200).path("data").path("missingParties").toString()).isEqualTo("[\"BRAND\",\"CREATOR\"]");
    call(owner,put(path+"/party"),Map.of("revision",1,"fields",Map.of("client_name","Other Brand")),400);
    var brandFields=Map.of("client_name","Brand test","client_address","Đà Nẵng","client_tax_code","123",
        "client_rep","Đại diện Brand","client_rep_title","Giám đốc","sign_place","Đà Nẵng");
    assertThat(call(brand,put(path+"/party"),Map.of("revision",1,"fields",brandFields),200)
        .path("data").path("missingParties").toString()).isEqualTo("[\"CREATOR\"]");
    var creatorFields=new HashMap<>(Map.of("contractor_name","Creator test","contractor_birth_date","2000-01-01",
        "contractor_id_no","12345","contractor_id_issue","2024 / Đà Nẵng","contractor_address","Đà Nẵng",
        "contractor_bank_account","888 test","contractor_tax_code","999"));
    call(owner,put(path+"/party"),Map.of("revision",2,"fields",creatorFields),200);

    when(provider.post(eq("/contracts/send"),any(),anyString())).thenReturn(json.readTree("{\"id\":\"remote-one\"}"),
        json.readTree("{\"id\":\"remote-two\"}"));
    var draft=json.readTree("{\"processingStatus\":\"ready\",\"status\":\"draft\"}");
    when(provider.get("/contracts/{id}","remote-one")).thenReturn(draft);
    when(provider.get("/contracts/{id}","remote-two")).thenReturn(draft);
    byte[] original=pdf.render("Bản hợp đồng",List.of("Thông tin demo"));
    when(provider.pdf("remote-one",false)).thenReturn(original);
    when(provider.pdf("remote-two",false)).thenReturn(original);
    var attempt=request(brand,path+"/draft",Map.of("revision",3),200).path("attemptId").asText();
    request(brand,path+"/refresh",null,200);
    preview(path,attempt);
    creatorFields.put("contractor_address","Hà Nội");
    call(owner,put("/me/contract-profile"),creatorFields,200);
    assertThat(call(brand,get(path),null,200).path("data").path("draftNeedsRefresh").asBoolean()).isTrue();
    request(brand,path+"/submit",Map.of("revision",3,"attemptId",attempt),409);

    var next=request(brand,path+"/draft",Map.of("revision",3),200).path("attemptId").asText();
    assertThat(next).isNotEqualTo(attempt);
    request(brand,path+"/refresh",null,200);
    preview(path,next);
    request(brand,path+"/submit",Map.of("revision",3,"attemptId",next),200);
    call(owner,put(path+"/party"),Map.of("revision",3,"fields",creatorFields),409);
    request(owner,path+"/signing-link",null,409);
    when(provider.get("/contracts/{id}","remote-two")).thenReturn(json.createObjectNode().put("status","in_signing"));
    var listed = json.createObjectNode();
    var brandSigner = listed.putArray("data").addObject().put("status","signed");
    brandSigner.putObject("externalSigner").put("email",brand.getEmail());
    when(provider.get("/contracts/{id}/signers","remote-two")).thenReturn(listed);
    var released = request(brand,path+"/refresh",null,200);
    assertThat(released.path("brandSigned").asBoolean()).isTrue();
    assertThat(released.path("released").asBoolean()).isTrue();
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
    when(provider.post(eq("/contracts/{id}/signing-links"),any(),anyString(),eq("remote-two"))).thenReturn(links);
    assertThat(request(owner,path+"/signing-link",null,200).path("url").asText()).endsWith("/creator");
    when(provider.get("/contracts/{id}","remote-two")).thenReturn(remote("completed","signed","signed"));
    byte[] signed=pdf.render("Hợp đồng đã ký",List.of("Bản demo"));
    when(storage.readContractPdf(signedKey)).thenReturn(signed);
    when(provider.pdf("remote-two",true)).thenReturn(signed);
    when(provider.get("/contracts/{id}/audit-trail","remote-two"))
        .thenReturn(json.createObjectNode().put("documentSha256","wrong-hash"),
            json.createObjectNode().put("documentSha256",ContractStorageService.hash(signed)));

    String event="{\"id\":\"test-event\",\"event\":\"contract.completed\",\"data\":{\"contractId\":\"remote-two\"}}";
    mvc.perform(post("/webhooks/econtract").contentType("application/json").content(event)
        .header("X-Econtract-Signature","invalid")).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
    mvc.perform(post("/webhooks/econtract").contentType("application/json").content(event)
        .header("X-Econtract-Signature",signature(event))).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isServiceUnavailable());
    request(brand,dealPath+"/start",Map.of("expectedRevision",3),409);
    for(int i=0;i<2;i++) mvc.perform(post("/webhooks/econtract").contentType("application/json").content(event)
        .header("X-Econtract-Signature",signature(event))).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNoContent());
    assertThat(jdbc.queryForObject("select count(*) from collaboration_contract where collaboration_id=?",Integer.class,id)).isEqualTo(1);
    for (var signer : List.of(brand, owner)) {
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
