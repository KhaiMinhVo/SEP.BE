package com.influencermatch.backend.cooperation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.influencermatch.backend.contract.ContractStorageService;
import com.influencermatch.backend.user.enums.Role;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.mock.web.MockMultipartFile;

class ContractPostgresIntegrationTest extends ExecutionScenarioSupport {
  @Override boolean startImmediately() { return false; }
  @Autowired ContractStorageService pdfs;
  @MockBean CollaborationVideoStorage files;
  final Map<UUID,byte[]> objects = new ConcurrentHashMap<>();
  String contracts;

  @BeforeEach void artifacts() {
    contracts = root + "/contracts";
    when(files.storeContractPdf(any())).thenAnswer(call -> save(call.getArgument(0)));
    when(files.storeContractWord(any())).thenAnswer(call -> save(call.getArgument(0)));
    when(files.readContractPdf(any())).thenAnswer(call -> objects.get(call.getArgument(0)));
  }

  private UUID save(byte[] bytes) {
    UUID id = UUID.randomUUID();
    objects.put(id, bytes);
    return id;
  }

  private UUID oldContract(boolean complete) throws Exception {
    byte[] archived = pdfs.render("Bản OTP", List.of("Nội dung đã lưu"));
    var key = save(archived);
    var hash = ContractStorageService.hash(archived);
    var id = UUID.randomUUID();
    jdbc.update("""
        insert into collaboration_contract(id,collaboration_id,proposal_id,proposal_revision,locked_terms,
            status,signing_method,verification_level,draft_key,draft_sha256,final_key,final_sha256,termination_reason)
        select ?,?,p.id,p.revision,jsonb_build_object('fee',p.fee,'currency',p.currency,'deliverables',p.deliverables),
          ?,'PORTAL_OTP',?,?,?,?,?,?
        from cooperation_proposal p where p.deal_id=?
        """, id, collaboration, complete ? "SIGNED" : "SUPERSEDED", complete ? "OTP_CONFIRMED" : null,
        key.toString(), hash, complete ? key.toString() : null, complete ? hash : null,
        complete ? null : "HAND_SIGNATURE_REQUIRED", deal);
    return id;
  }

  @Test void completedOtpContractRemainsDownloadable() throws Exception {
    var id = oldContract(true);
    call(owner, get(contracts), null, 200);
    mvc.perform(get(contracts + "/" + id + "/file").header("Authorization", "Bearer " + jwt.generateToken(owner)))
        .andExpect(status().isOk());
    call(account(Role.BRAND), get(contracts + "/" + id + "/file"), null, 403);
    assertThat(call(brand, get(root + "/hand-signature-deal"), null, 200).path("data").isEmpty()).isTrue();
  }

  @Test void pendingOtpContractMovesToHandSignaturesOnExistingCollaboration() throws Exception {
    UUID previous = oldContract(false);
    assertThat(call(brand, get(root + "/hand-signature-deal"), null, 200).path("data").path("id").asText()).isEqualTo(deal.toString());
    String brandPath = "/campaigns/" + campaign + "/deals/" + deal + "/contract";
    String creatorPath = "/creators/portal/cooperation-deals/" + deal + "/contract";
    String draft = request(brand, brandPath + "/draft", Map.of("revision", 3, "extraTerms", ""), 200).path("draftId").asText();
    var scan = new MockMultipartFile("file", "scan.pdf", "application/pdf", pdfs.render("Bản ký", List.of("Chữ ký")));
    String brandSigned = call(brand, multipart(brandPath + "/signed").file(scan).param("revision", "3")
        .param("documentId", draft), null, 200).path("data").path("brandSignedId").asText();
    request(brand, brandPath + "/send-legacy", Map.of("revision", 3, "documentId", brandSigned), 200);
    String both = call(owner, multipart(creatorPath + "/signed").file(scan).param("revision", "3")
        .param("documentId", brandSigned), null, 200).path("data").path("bothSignedId").asText();
    var result = request(owner, creatorPath + "/confirm", Map.of("revision", 3, "documentId", both), 200);
    assertThat(result.path("collaborationId").asText()).isEqualTo(collaboration.toString());
    assertThat(jdbc.queryForObject("select count(*) from collaboration where campaign_id=?", Integer.class, campaign)).isEqualTo(1);
    assertThat(jdbc.queryForObject("select status from collaboration_contract where id=?", String.class, previous)).isEqualTo("SUPERSEDED");
  }

  @Test void certificateRequiresCompletionAndReturnsSameArtifactOnRetry() throws Exception {
    String endpoint=contracts+"/acceptance-certificate";
    call(brand,post(endpoint),null,409);
    jdbc.update("update collaboration set status='COMPLETED',completed_at=now() where id=?",collaboration);
    var first=mvc.perform(post(endpoint).header("Authorization","Bearer "+jwt.generateToken(brand)))
      .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn().getResponse().getContentAsByteArray();
    var again=mvc.perform(post(endpoint).header("Authorization","Bearer "+jwt.generateToken(brand)))
      .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn().getResponse().getContentAsByteArray();
    assertThat(first).isEqualTo(again);
    assertThat(new String(first,0,5,java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
    assertThat(jdbc.queryForObject("select count(*) from acceptance_certificate where collaboration_id=?",Integer.class,collaboration)).isEqualTo(1);
  }
}
