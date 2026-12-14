package com.influencermatch.backend.contract;

import java.util.UUID;

public interface ContractSigningProvider {
  record Challenge(UUID contractId, int version, String draftSha256, String partyRole, String signerContact) {}
  String generateCode();
  byte[] digest(Challenge challenge, String code);
  boolean verify(Challenge challenge, String code, byte[] storedDigest);
}
