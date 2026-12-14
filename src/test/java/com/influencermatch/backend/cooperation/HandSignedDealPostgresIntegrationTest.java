package com.influencermatch.backend.cooperation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.influencermatch.backend.contract.ContractStorageService;
import com.influencermatch.backend.user.enums.Role;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.mock.web.MockMultipartFile;

class HandSignedDealPostgresIntegrationTest extends ExecutionScenarioSupport {
  @Override boolean confirmImmediately() { return false; }
  @Autowired ContractStorageService pdfs;
  @MockBean CollaborationVideoStorage storage;
  Map<UUID,byte[]> objects = new ConcurrentHashMap<>();
  String brandContract;
  String creatorContract;

  @BeforeEach void storage() {
    brandContract = "/campaigns/" + campaign + "/deals/" + deal + "/contract";
    creatorContract = "/creators/portal/cooperation-deals/" + deal + "/contract";
    when(storage.storeContractPdf(any())).thenAnswer(call -> store(call.getArgument(0)));
    when(storage.storeContractWord(any())).thenAnswer(call -> store(call.getArgument(0)));
    when(storage.readContractPdf(any())).thenAnswer(call -> objects.get(call.getArgument(0)));
  }

  private UUID store(byte[] file) {
    UUID key = UUID.randomUUID();
    objects.put(key, file);
    return key;
  }

  private MockMultipartFile scan(String name) throws Exception {
    return new MockMultipartFile("file", "scan.pdf", "application/pdf", pdfs.render(name, List.of("Ký tay")));
  }

  @Test void signedInvitationRequiresBothScansAndCommitsExactlyOnce() throws Exception {
    String invitations = brandContract.replace("/contract", "/invitations");
    request(brand, invitations, Map.of("expectedRevision", 2, "deliveryMethod", "PORTAL_ONLY"), 409);
    String first = request(brand, brandContract + "/draft", Map.of("revision", 2, "extraTerms", ""), 200).path("draftId").asText();
    String edited = request(brand, brandContract + "/draft",
        Map.of("revision", 2, "extraTerms", "Bàn giao bản gốc", "previousDraftId", first), 200).path("draftId").asText();
    String draft = call(brand, multipart(brandContract + "/draft").file(scan("Điều khoản đã chỉnh sửa"))
        .param("revision", "2").param("previousDraftId", edited), null, 200).path("data").path("draftId").asText();
    call(brand, multipart(brandContract + "/signed").file(scan("Bản cũ")).param("revision", "2").param("documentId", first), null, 409);
    String signed = call(brand, multipart(brandContract + "/signed").file(scan("Brand"))
        .param("revision", "2").param("documentId", draft), null, 200).path("data").path("brandSignedId").asText();
    call(owner, get(creatorContract + "/files/" + signed), null, 404);
    request(brand, invitations, Map.of("expectedRevision", 2, "deliveryMethod", "PORTAL_ONLY", "signedDocumentId", signed), 200);
    call(account(Role.CREATOR), get(creatorContract + "/files/" + signed), null, 404);
    request(owner, creatorContract + "/confirm", Map.of("revision", 2, "documentId", signed), 409);
    String both = call(owner, multipart(creatorContract + "/signed").file(scan("Brand và Creator"))
        .param("revision", "2").param("documentId", signed), null, 200).path("data").path("bothSignedId").asText();
    var body = Map.of("revision", 2, "documentId", both);
    jdbc.update("update campaign set total_budget=9999 where id=?", campaign);
    request(owner, creatorContract + "/confirm", body, 409);
    assertThat(call(owner, get(creatorContract), null, 200).path("data").path("bothSignedId").asText()).isEqualTo(both);
    jdbc.update("update campaign set total_budget=10000 where id=?", campaign);
    String key = UUID.randomUUID().toString();
    com.fasterxml.jackson.databind.JsonNode result;
    try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var firstConfirm = pool.submit(() -> request(owner, creatorContract + "/confirm", body, 200, key));
      var secondConfirm = pool.submit(() -> request(owner, creatorContract + "/confirm", body, 200, key));
      result = firstConfirm.get();
      assertThat(secondConfirm.get()).isEqualTo(result);
    }
    assertThat(jdbc.queryForObject("select count(*) from collaboration where campaign_id=?", Integer.class, campaign)).isEqualTo(1);
    assertThat(jdbc.queryForObject("select signing_method from collaboration_contract where collaboration_id=?",
        String.class, UUID.fromString(result.path("collaborationId").asText()))).isEqualTo("HAND_SIGNED");
  }
}
