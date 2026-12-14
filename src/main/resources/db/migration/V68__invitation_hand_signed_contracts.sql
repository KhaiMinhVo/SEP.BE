ALTER TABLE collaboration_contract
  DROP CONSTRAINT collaboration_contract_signing_method_check,
  DROP CONSTRAINT collaboration_contract_verification_level_check,
  ADD CHECK (signing_method IN ('PORTAL_OTP','GUEST_LINK_OTP','EXTERNAL_UPLOAD','HAND_SIGNED')),
  ADD CHECK (verification_level IN ('OTP_CONFIRMED','PROVIDER_VERIFIED','BRAND_UPLOADED_EXTERNAL','HAND_SIGNED_UPLOAD'));
-- Replace the original cross-column SIGNED constraint by locating it by definition.
DO $$
DECLARE old_check text;
BEGIN
  SELECT conname INTO STRICT old_check FROM pg_constraint
  WHERE conrelid='collaboration_contract'::regclass AND contype='c'
    AND pg_get_constraintdef(oid) LIKE '%SIGNED%PROVIDER_VERIFIED%final_key%';
  EXECUTE format('ALTER TABLE collaboration_contract DROP CONSTRAINT %I',old_check);
END $$;
ALTER TABLE collaboration_contract ADD CHECK (
  status <> 'SIGNED' OR (verification_level IS NOT NULL AND verification_level IN
    ('OTP_CONFIRMED','PROVIDER_VERIFIED','HAND_SIGNED_UPLOAD') AND final_key IS NOT NULL));

CREATE TABLE deal_contract_document (
  id uuid PRIMARY KEY,
  deal_id uuid NOT NULL REFERENCES cooperation_deal(id),
  proposal_id uuid NOT NULL REFERENCES cooperation_proposal(id),
  document_type text NOT NULL CHECK (document_type IN ('DRAFT','BRAND_SIGNED','BOTH_SIGNED')),
  parent_id uuid REFERENCES deal_contract_document(id),
  pdf_key uuid NOT NULL,
  pdf_sha256 char(64) NOT NULL,
  word_key uuid,
  word_sha256 char(64),
  extra_terms text NOT NULL DEFAULT '',
  uploaded_by uuid NOT NULL REFERENCES "user"(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  sequence_no bigint GENERATED ALWAYS AS IDENTITY,
  CHECK ((word_key IS NULL) = (word_sha256 IS NULL))
);
CREATE INDEX deal_contract_document_lookup ON deal_contract_document(deal_id, proposal_id, sequence_no DESC);

CREATE TABLE deal_contract_delivery (
  document_id uuid PRIMARY KEY REFERENCES deal_contract_document(id),
  invitation_id uuid UNIQUE REFERENCES cooperation_invitation(id)
);

UPDATE contract_guest_token SET revoked_at=now() WHERE revoked_at IS NULL;
UPDATE contract_party_signature SET otp_hmac=NULL, otp_expires_at=NULL WHERE signed_at IS NULL;
UPDATE collaboration_contract
SET status='SUPERSEDED', termination_reason='HAND_SIGNATURE_REQUIRED', state_version=state_version+1
WHERE status IN ('DRAFT','PENDING_BRAND','PENDING_CREATOR');
