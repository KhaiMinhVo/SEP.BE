package com.influencermatch.backend.cooperation;

import com.influencermatch.backend.auth.service.VerificationEmailSender;
import com.influencermatch.backend.contract.ContractStorageService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
@Slf4j
class EContractCompletionMail {
  private final DealStore store;
  private final ContractStorageService files;
  private final VerificationEmailSender mail;

  @Scheduled(fixedDelay = 3000)
  @Transactional
  public void dispatch() {
    var job = store.optional("""
        select m.attempt_id,m.signer_index,c.final_key,c.final_sha256,
               a.provider_data->'payload'->'signers'->(m.signer_index)->>'email' as email
        from econtract_completion_mail m
        join cooperation_econtract_attempt a on a.id=m.attempt_id
        join collaboration_contract c on c.collaboration_id=a.collaboration_id
        where a.state='COMPLETED' and c.status='SIGNED' and c.signing_method='ECONTRACT'
          and c.final_key is not null and m.sent_at is null and m.next_try<=now()
        order by m.next_try limit 1 for update of m skip locked
        """);
    if (job.isEmpty()) return;
    var row = job.get();
    Object id = row.get("attempt_id"), signer = row.get("signer_index");
    try {
      byte[] pdf = files.read(new ContractStorageService.StoredPdf(
          UUID.fromString(row.get("final_key").toString()),row.get("final_sha256").toString()));
      mail.sendSignedContract(row.get("email").toString(),pdf);
    } catch (RuntimeException ex) {
      log.warn("Signed PDF delivery failed for attempt {} signer {} ({})",id,signer,ex.getClass().getSimpleName());
      store.db.update("""
          update econtract_completion_mail set retries=retries+1,
          next_try=now()+interval '1 minute' * least(60, power(2,least(retries,6)))
          where attempt_id=? and signer_index=?
          """,id,signer);
      return;
    }
    store.db.update("update econtract_completion_mail set sent_at=now() where attempt_id=? and signer_index=?",id,signer);
  }
}
