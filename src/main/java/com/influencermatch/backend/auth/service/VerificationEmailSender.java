package com.influencermatch.backend.auth.service;

public interface VerificationEmailSender {
  void requireConfigured();

  void send(String email, String otp);

  default void sendSignedContract(String email, byte[] pdf) { throw new IllegalStateException("Contract email unavailable"); }
  default void sendSignatureCode(String email, String code, String name, String campaign, String brand, String fee) {
    sendContractCode(email, code);
  }
  default void sendContractCode(String email, String code) { throw new IllegalStateException("Contract email unavailable"); }
  default void sendContractLink(String email, String link) { throw new IllegalStateException("Contract email unavailable"); }

  void sendCreatorInvitation(String email, String link);

  default void sendCooperationAccountAccess(String email, String link, boolean creatorAccount) {
    throw new IllegalStateException("Account access email sender unavailable");
  }

  void sendCreatorClaimInvitation(String email, String link);

  default void sendCooperationInvitation(String email, String link) {
    throw new IllegalStateException("Cooperation sender unavailable");
  }

  void sendPasswordSetup(String email, String otp);

  void sendPasswordReset(String email, String otp);
}
