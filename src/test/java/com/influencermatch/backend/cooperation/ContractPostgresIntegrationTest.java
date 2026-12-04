package com.influencermatch.backend.cooperation;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.influencermatch.backend.auth.service.VerificationEmailSender;
import com.influencermatch.backend.contract.ContractSigningProvider;
import com.influencermatch.backend.user.enums.Role;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.*;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties="CONTRACT_OTP_HMAC_KEY=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=")
class ContractPostgresIntegrationTest extends ExecutionScenarioSupport {
  @Override boolean startImmediately() { return false; }
  @MockBean CollaborationVideoStorage files;
  @MockBean VerificationEmailSender mail;
  final Map<UUID,byte[]> objects=new ConcurrentHashMap<>();
  String contracts;
  @BeforeEach void artifacts() {
    contracts=root+"/contracts";
    when(files.storeContractPdf(any())).thenAnswer(call->{UUID id=UUID.randomUUID();objects.put(id,call.getArgument(0));return id;});
    when(files.readContractPdf(any())).thenAnswer(call->objects.get(call.getArgument(0)));
  }
  @Test void draftIsImmutableAcrossRetriesAndRestrictedToParticipants() throws Exception {
    String key=UUID.randomUUID().toString();
    var draft=request(brand,contracts,Map.of("extraTerms","Demo"),200,key);
    assertThat(request(brand,contracts,Map.of("extraTerms","Demo"),200,key)).isEqualTo(draft);
    request(brand,contracts,Map.of("extraTerms","Changed"),409,key);
    assertThat(draft.path("lockedTerms").path("fee").asInt()).isEqualTo(10000);
    var other=account(Role.BRAND);
    call(other,get(contracts),null,403);
    call(other,get(contracts+"/"+draft.path("id").asText()+"/file"),null,403);
    call(owner,get(contracts),null,200);
    jdbc.update("update collaboration set contract_policy='VERIFIED_SIGNATURE_REQUIRED' where id=?",collaboration);
    request(brand,"/campaigns/"+campaign+"/deals/"+deal+"/start",Map.of("expectedRevision",3),409);
  }
  @Test void portalSignaturesGateStartAndCannotBeRevoked() throws Exception {
    jdbc.update("update collaboration set contract_policy='VERIFIED_SIGNATURE_REQUIRED' where id=?",collaboration);
    var draft=request(brand,contracts,Map.of("extraTerms","Demo"),200);
    String id=draft.path("id").asText(), signing="/contracts/"+id;
    request(brand,contracts+"/"+id+"/send",Map.of("expectedVersion",1,"method","PORTAL_OTP"),200);
    call(brand,post(signing+"/otp"),null,200);
    call(brand,post(signing+"/otp"),null,409);
    var brandOtp=org.mockito.ArgumentCaptor.forClass(String.class);
    verify(mail).sendContractCode(eq(brand.getEmail()),brandOtp.capture());
    String key=UUID.randomUUID().toString();
    var body=Map.of("expectedVersion",2,"code",brandOtp.getValue());
    call(brand,post(signing+"/sign").header("Idempotency-Key",key),body,200);
    call(brand,post(signing+"/sign").header("Idempotency-Key",key),body,200);
    call(owner,post(signing+"/otp"),null,200);
    var creatorOtp=org.mockito.ArgumentCaptor.forClass(String.class);
    verify(mail).sendContractCode(eq(owner.getEmail()),creatorOtp.capture());
    call(owner,post(signing+"/sign").header("Idempotency-Key",UUID.randomUUID().toString()),
      Map.of("expectedVersion",3,"code",creatorOtp.getValue()),200);
    var signed=call(owner,get(contracts),null,200).path("data");
    assertThat(signed.path("verificationLevel").asText()).isEqualTo("OTP_CONFIRMED");
    request(brand,contracts+"/"+id+"/revoke",Map.of("expectedVersion",4,"reason","test"),409);
    request(brand,"/campaigns/"+campaign+"/deals/"+deal+"/start",Map.of("expectedRevision",3),200);
  }
  @Test void guestVerifiesEmailBeforeReadingAndSignsOnce() throws Exception {
    jdbc.update("update collaboration set master_id=null,contract_policy='VERIFIED_SIGNATURE_REQUIRED' where id=?",collaboration);
    jdbc.update("update creator set master_id=null,authorized_at=null,source_type='PUBLIC' where id=?",channel);
    String email="guest@example.test";
    var draft=request(brand,contracts,Map.of("extraTerms",""),200);
    String id=draft.path("id").asText();
    request(brand,contracts+"/"+id+"/send",Map.of("expectedVersion",1,"method","GUEST_LINK_OTP","email",email),200);
    call(brand,post("/contracts/"+id+"/otp"),null,200);
    var code=org.mockito.ArgumentCaptor.forClass(String.class);
    verify(mail).sendContractCode(eq(brand.getEmail()),code.capture());
    request(brand,"/contracts/"+id+"/sign",Map.of("expectedVersion",2,"code",code.getValue()),200);
    var url=org.mockito.ArgumentCaptor.forClass(String.class);
    verify(mail).sendContractLink(eq(email),url.capture());
    String token=url.getValue().split("#token=")[1],guest="/contracts/guest";
    var preview=call(null,get(guest+"/preview").param("token",token),null,200).path("data");
    assertThat(preview.toString()).doesNotContain(email,"draft_key","lockedTerms");
    call(null,get(guest+"/file").header("X-Contract-Session",token),null,403);
    call(null,post(guest+"/otp"),Map.of("token",token),200);
    verify(mail).sendContractCode(eq(email),code.capture());
    String session=call(null,post(guest+"/verify-otp"),Map.of("token",token,"code",code.getValue()),200).path("data").path("session").asText();
    var body=Map.of("expectedVersion",3);
    String key=UUID.randomUUID().toString();
    for (int i=0;i<2;i++) call(null,post(guest+"/sign").header("X-Contract-Session",session).header("Idempotency-Key",key),body,200);
    call(null,get(guest+"/file").header("X-Contract-Session",session),null,403);
    var result=call(brand,get(contracts),null,200).path("data");
    assertThat(result.path("verificationLevel").asText()).isEqualTo("OTP_CONFIRMED");
    assertThat(result.path("contactSource").asText()).isEqualTo("BRAND_PROVIDED_UNVERIFIED");
    assertThat(jdbc.queryForObject("select count(*) from contract_party_signature where contract_id=? and signed_at is not null",Integer.class,UUID.fromString(id))).isEqualTo(2);
  }

  @Test void uploadAndTerminationPreserveFileAndProvenance() throws Exception {
    String id=request(brand,contracts,Map.of("extraTerms",""),200).path("id").asText();
    String url=contracts+"/"+id+"/external-upload";
    var bad=new org.springframework.mock.web.MockMultipartFile("file","fake.pdf","application/pdf",new byte[]{1,2,3});
    call(brand,multipart(url).file(bad).param("expectedVersion","1").header("Idempotency-Key","invalid-file"),null,400);
    var pdf=new org.springframework.mock.web.MockMultipartFile("file","signed.pdf","application/pdf",objects.values().iterator().next());
    var uploaded=call(brand,multipart(url).file(pdf).param("expectedVersion","1").header("Idempotency-Key","valid-file"),null,200).path("data");
    assertThat(uploaded.path("verificationLevel").asText()).isEqualTo("BRAND_UPLOADED_EXTERNAL");
    String start="/campaigns/"+campaign+"/deals/"+deal+"/start";
    jdbc.update("update collaboration set contract_policy='VERIFIED_SIGNATURE_REQUIRED' where id=?",collaboration);
    request(brand,start,Map.of("expectedRevision",3),409);
    jdbc.update("update collaboration set contract_policy='DOCUMENT_REQUIRED' where id=?",collaboration);
    request(brand,start,Map.of("expectedRevision",3),200);
    request(brand,contracts+"/"+id+"/revoke",Map.of("expectedVersion",2,"reason","test"),409);
    request(brand,contracts+"/"+id+"/termination",Map.of("expectedVersion",2,"reason","mutual agreement"),200);
    assertThat(jdbc.queryForObject("select status from collaboration where id=?",String.class,collaboration)).isEqualTo("IN_PROGRESS");
    assertThat(jdbc.queryForObject("select final_sha256 from collaboration_contract where id=?",String.class,UUID.fromString(id))).hasSize(64);
  }

  @Test void badCodesCommitAttemptCountsAndBlockResendUntilLockExpires() throws Exception {
    String id=request(brand,contracts,Map.of("extraTerms",""),200).path("id").asText();
    request(brand,contracts+"/"+id+"/send",Map.of("method","PORTAL_OTP","expectedVersion",1),200);
    String base="/contracts/"+id;
    call(brand,post(base+"/otp"),null,200);
    var sent=org.mockito.ArgumentCaptor.forClass(String.class);
    verify(mail).sendContractCode(eq(brand.getEmail()),sent.capture());
    String wrong=sent.getValue().equals("000000")?"111111":"000000";
    for(int i=0;i<5;i++) request(brand,base+"/sign",Map.of("expectedVersion",2,"code",wrong),403);
    UUID contract=UUID.fromString(id);
    assertThat(jdbc.queryForObject("select failed_attempts from contract_party_signature where contract_id=?",Integer.class,contract)).isEqualTo(5);
    jdbc.update("update contract_party_signature set otp_sent_at=now()-interval '2 minutes' where contract_id=?",contract);
    call(brand,post(base+"/otp"),null,409);
    request(brand,base+"/sign",Map.of("expectedVersion",2,"code",sent.getValue()),403);
    jdbc.update("update contract_party_signature set locked_until=now()-interval '1 minute' where contract_id=?",contract);
    call(brand,post(base+"/otp"),null,200);
    verify(mail,times(2)).sendContractCode(eq(brand.getEmail()),sent.capture());
    jdbc.update("update contract_party_signature set otp_expires_at=now()-interval '1 second' where contract_id=?",contract);
    request(brand,base+"/sign",Map.of("expectedVersion",2,"code",sent.getValue()),403);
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
  @Test void concurrentDraftRequestsWithSameKeyReturnOneDocument() throws Exception {
    String key=UUID.randomUUID().toString();
    var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
    var start=new java.util.concurrent.CountDownLatch(1);
    java.util.concurrent.Callable<String> create=()->{
      start.await();
      return request(brand,contracts,Map.of("extraTerms","Demo"),200,key).path("id").asText();
    };
    try {
      var first=pool.submit(create);
      var second=pool.submit(create);
      start.countDown();
      assertThat(first.get(30,java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(second.get(30,java.util.concurrent.TimeUnit.SECONDS));
      assertThat(objects).hasSize(1);
    } finally { pool.shutdownNow(); }
  }

  @Test void creatorEmailAndGuestDocumentAreProtected() throws Exception {
    var draft=request(brand,contracts,Map.of("extraTerms",""),200);
    String send=contracts+"/"+draft.path("id").asText()+"/send";
    request(brand,send,Map.of("expectedVersion",1,"method","PORTAL_OTP","email","changed@example.test"),409);
    request(brand,send,Map.of("expectedVersion",1,"method","GUEST_LINK_OTP","email","changed@example.test"),409);
    jdbc.update("update \"user\" set email_verified=false where id=?",owner.getId());
    request(brand,send,Map.of("expectedVersion",1,"method","PORTAL_OTP"),409);
    call(null,get("/contracts/guest/file").header("X-Contract-Session","invalid"),null,403);
  }
}
