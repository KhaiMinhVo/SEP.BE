package com.influencermatch.backend.contract;

import com.fasterxml.jackson.databind.*;
import com.influencermatch.backend.exception.*;
import com.influencermatch.backend.security.permission.Permissions;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ContractWrites {
  private final JdbcTemplate db;
  private final ObjectMapper mapper;
  public interface Command { Object run() throws IOException; }

  @Transactional(rollbackFor=Exception.class)
  public JsonNode run(String scope,String key,Object input,Command command) throws IOException {
    if(key==null || key.isBlank() || key.length()>100) throw new ValidationException("Invalid Idempotency-Key");
    var actor=Permissions.actor().getId();
    String hash=ContractStorageService.hash(mapper.writeValueAsBytes(input));
    db.queryForList("select pg_advisory_xact_lock(hashtextextended(?,0))", actor+":"+scope+":"+key);
    var prior=db.queryForList("select request_hash,response::text as response from cooperation_idempotency where actor_id=? and scope=? and key=?",
        actor,scope,key);
    if (!prior.isEmpty()) {
      if (!hash.equals(prior.getFirst().get("request_hash"))) throw new BusinessException(ErrorCode.DEAL_STATE_CONFLICT,"Idempotency key reused for different input");
      return mapper.readTree((String)prior.getFirst().get("response"));
    }
    JsonNode result=mapper.valueToTree(command.run());
    if (!result.isBoolean() || result.booleanValue())
      db.update("insert into cooperation_idempotency(actor_id,scope,key,request_hash,response,created_at) values(?,?,?,?,?::jsonb,now())",
          actor,scope,key,hash,mapper.writeValueAsString(result));
    return result;
  }
}
