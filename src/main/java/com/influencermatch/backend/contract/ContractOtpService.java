package com.influencermatch.backend.contract;

import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import com.influencermatch.backend.exception.*;
import com.influencermatch.backend.auth.service.VerificationEmailSender;

@Service
@RequiredArgsConstructor
@Transactional(propagation=Propagation.MANDATORY)
public class ContractOtpService {
  private final JdbcTemplate db;
  private final ContractSigningProvider provider;
  private final VerificationEmailSender mail;

  public void send(ContractSigningProvider.Challenge c,String source) {
    String code=provider.generateCode();
    int updated=db.update("""
        insert into contract_party_signature(id,contract_id,version,party_role,signer_contact,contact_source,draft_sha256,
          otp_hmac,otp_sent_at,otp_expires_at) values(?,?,?,?,?,?,?,?,now(),now()+interval '5 minutes')
        on conflict(contract_id,version,party_role) do update set
          otp_hmac=excluded.otp_hmac,otp_sent_at=now(),otp_expires_at=excluded.otp_expires_at,
          failed_attempts=case when contract_party_signature.locked_until<=now() then 0 else contract_party_signature.failed_attempts end,
          locked_until=null, used_at=null
        where contract_party_signature.signed_at is null and contract_party_signature.otp_sent_at<=now()-interval '60 seconds'
          and (contract_party_signature.locked_until is null or contract_party_signature.locked_until<=now())
          and contract_party_signature.signer_contact=excluded.signer_contact and contract_party_signature.draft_sha256=excluded.draft_sha256
        """,UUID.randomUUID(),c.contractId(),c.version(),c.partyRole(),c.signerContact(),source,c.draftSha256(),provider.digest(c,code));
    if (updated!=1) throw new BusinessException(ErrorCode.DEAL_STATE_CONFLICT,"OTP resend unavailable");
    mail.requireConfigured();
    mail.sendContractCode(c.signerContact(),code);
  }

  // The caller must commit a rejected attempt before returning its HTTP error.
  public boolean verify(ContractSigningProvider.Challenge c,String code) {
    var rows=db.queryForList("""
        select id,otp_hmac from contract_party_signature where contract_id=? and version=? and party_role=?
        and signer_contact=? and draft_sha256=? and used_at is null and signed_at is null and otp_expires_at>now()
        and (locked_until is null or locked_until<=now()) for update
        """,c.contractId(),c.version(),c.partyRole(),c.signerContact(),c.draftSha256());
    if (rows.isEmpty()) return false;
    var r=rows.getFirst();
    if (!provider.verify(c,code,(byte[])r.get("otp_hmac"))) {
      db.update("""
          update contract_party_signature set failed_attempts=failed_attempts+1,
          locked_until=case when failed_attempts+1>=5 then now()+interval '15 minutes' end where id=?
          """,r.get("id"));
      return false;
    }
    db.update("update contract_party_signature set used_at=now(),otp_hmac=null where id=?",r.get("id"));
    return true;
  }
}
