package com.influencermatch.backend.cooperation;

import com.fasterxml.jackson.databind.JsonNode;
import com.influencermatch.backend.auth.service.VerificationEmailSender;
import com.influencermatch.backend.contract.ContractSigningProvider;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@RequiredArgsConstructor
class EContractOtp {
  private final DealStore store;
  private final ContractSigningProvider codes;

  void requireConfigured(Map<String,Object> a) {
    if (!required(a)) return;
    mail.requireConfigured();
    var person = signer(store.decode(a.get("provider_data")),true);
    try {
      codes.digest(challenge(a,person,true),codes.generateCode());
    } catch (IllegalArgumentException | IllegalStateException badKey) {
      throw new com.influencermatch.backend.exception.BusinessException(
          com.influencermatch.backend.exception.ErrorCode.EMAIL_DELIVERY_UNAVAILABLE,
          "Contract signature verification is not configured.");
    }
  }
  private final VerificationEmailSender mail;
  private final PlatformTransactionManager transactions;

  record View(String otpStatus, String maskedEmail, Instant otpExpiresAt, Instant resendAvailableAt,
              Instant lockedUntil, Integer remainingAttempts, Instant serverTime, String campaign, String fee) {}

  static boolean required(Map<String,Object> a) { return Boolean.TRUE.equals(a.get("otp_required")); }

  boolean verified(Map<String,Object> a, boolean brand) {
    return required(a) && store.optional("""
        select id from cooperation_econtract_otp where attempt_id=? and party_role=? and verified_at is not null
        """,a.get("id"),role(brand)).isPresent();
  }

  private static String role(boolean brand) { return brand ? "BRAND" : "CREATOR"; }
  private static JsonNode signer(JsonNode data, boolean brand) {
    return data.path("payload").path("signers").path(brand ? 0 : 1);
  }

  private boolean matches(JsonNode person, boolean lock) {
    return store.optional("""
        select id from "user" where id=? and status='ACTIVE' and email_verified and lower(email)=lower(?)
        """ + (lock ? " for share" : ""), UUID.fromString(person.path("externalId").asText()),
        person.path("email").asText()).isPresent();
  }

  private Map<String,Object> row(Map<String,Object> a, boolean brand) {
    return store.optional("""
        select *, (select min(s) from unnest(send_history) s where s > now()-interval '30 minutes'
                     having count(*) >= 5) as oldest
        from cooperation_econtract_otp where attempt_id=? and party_role=?
        """,a.get("id"),role(brand)).orElse(Map.of());
  }

  private static Instant time(Map<String,Object> r, String key) {
    return r.get(key) instanceof Timestamp ts ? ts.toInstant() : null;
  }

  private static String campaign(JsonNode values) {
    return values.path("services").asText().lines().findFirst().orElse("");
  }

  View view(Map<String,Object> a, JsonNode data, boolean brand) {
    var person = signer(data,brand);
    var values = data.path("payload").path("templateValues");
    var r = row(a,brand);
    var now = store.now();
    var until = time(r,"locked_until");
    var expires = time(r,"otp_expires_at");
    var sent = time(r,"otp_sent_at");
    var oldest = time(r,"oldest");
    var resend = sent == null ? now : sent.plusSeconds(60);
    if (oldest != null && oldest.plusSeconds(1800).isAfter(resend)) resend = oldest.plusSeconds(1800);
    boolean locked = until != null && until.isAfter(now);
    if (locked && until.isAfter(resend)) resend = until;
    String state = !matches(person,false) ? "EMAIL_CHANGED" : locked ? "LOCKED" :
        r.isEmpty() ? "NOT_SENT" : "FAILED".equals(r.get("delivery")) ? "FAILED" :
        expires == null || !expires.isAfter(now) ? "EXPIRED" :
        "SENDING".equals(r.get("delivery")) ? "SENDING" : "PENDING";
    int failed = until != null && !locked ? 0 : (int)r.getOrDefault("failed_attempts",0);
    String email = person.path("email").asText();
    int at = email.indexOf('@');
    String masked = at < 1 ? "***" : email.substring(0,Math.min(2,at))+"*****"+email.substring(at);
    return new View(state,masked,expires,resend,locked ? until : null,5-failed,now,
        campaign(values),values.path("fee_amount").asText());
  }

  private ContractSigningProvider.Challenge challenge(Map<String,Object> a, JsonNode person, boolean brand) {
    return new ContractSigningProvider.Challenge((UUID)a.get("id"), ((Number)a.get("revision")).intValue(),
        a.get("preview_sha256")+":"+person.path("externalId").asText(),role(brand),person.path("email").asText());
  }

  // Callers hold the collaboration lock. Polling and webhook retries only request the first code.
  void send(Map<String,Object> a, JsonNode data, boolean brand, boolean automatic) {
    var person = signer(data,brand);
    var r = row(a,brand);
    if ((automatic && !r.isEmpty()) || r.get("verified_at") != null || !matches(person,true)) return;
    if (!r.isEmpty() && view(a,data,brand).resendAvailableAt().isAfter(store.now())) return;
    UUID user = UUID.fromString(person.path("externalId").asText());
    var challenge = challenge(a,person,brand);
    String code;
    byte[] digest;
    try {
      mail.requireConfigured();
      String generated;
      do { generated = codes.generateCode(); }
      while (codes.verify(challenge,generated,(byte[])r.get("otp_hmac")));
      code = generated;
      digest = codes.digest(challenge,code);
    } catch (RuntimeException unavailable) {
      store.db.update("""
          insert into cooperation_econtract_otp(id,attempt_id,user_id,party_role)
          values(?,?,?,?) on conflict (attempt_id,party_role) do update set delivery='FAILED',otp_hmac=null
          """,UUID.randomUUID(),a.get("id"),user,role(brand));
      return;
    }
    UUID key = UUID.randomUUID();
    store.db.update("""
        insert into cooperation_econtract_otp as o
          (id,attempt_id,user_id,party_role,otp_hmac,otp_sent_at,otp_expires_at,send_history,delivery)
        values(?,?,?,?,?,now(),now()+interval '5 minutes',array[now()],'SENDING')
        on conflict (attempt_id,party_role) do update set id=excluded.id,otp_hmac=excluded.otp_hmac,
          otp_sent_at=now(),otp_expires_at=excluded.otp_expires_at,delivery='SENDING',
          failed_attempts=case when o.locked_until <= now() then 0 else o.failed_attempts end,
          locked_until=null,send_history=array(select s from unnest(o.send_history) s
              where s > now()-interval '30 minutes') || array[now()]
        """,key,a.get("id"),user,role(brand),digest);
    store.db.update("""
        update cooperation_econtract_otp set send_count=cardinality(send_history),
        send_window_started_at=send_history[1] where id=?
        """,key);
    var values = data.path("payload").path("templateValues");
    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
      @Override public void afterCommit() {
        boolean delivered;
        try {
          mail.sendSignatureCode(challenge.signerContact(),code,person.path("name").asText(),
              campaign(values),values.path("client_name").asText(),values.path("fee_amount").asText());
          delivered = true;
        } catch (RuntimeException unavailable) { delivered = false; }
        String status = delivered ? "SENT" : "FAILED";
        var tx = new TransactionTemplate(transactions);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.executeWithoutResult(ignored -> store.db.update("""
            update cooperation_econtract_otp set delivery=?,otp_hmac=case when ?='FAILED' then null else otp_hmac end
            where id=? and verified_at is null
            """,status,status,key));
      }
    });
  }

  boolean verify(Map<String,Object> a, JsonNode data, boolean brand, String input) {
    var person = signer(data,brand);
    if (!matches(person,true) || !"PENDING".equals(view(a,data,brand).otpStatus())) return false;
    var r = row(a,brand);
    if (r.get("verified_at") != null || !person.path("externalId").asText().equals(r.get("user_id").toString())) return false;
    if (!codes.verify(challenge(a,person,brand),input,(byte[])r.get("otp_hmac"))) {
      store.db.update("""
          update cooperation_econtract_otp set failed_attempts=failed_attempts+1,
          locked_until=case when failed_attempts>=4 then now()+interval '15 minutes' end
          where id=? and verified_at is null
          """,r.get("id"));
      return false;
    }
    return store.db.update("""
        update cooperation_econtract_otp set verified_at=now(),otp_hmac=null
        where id=? and verified_at is null and otp_expires_at>now()
        """,r.get("id")) == 1;
  }
}
