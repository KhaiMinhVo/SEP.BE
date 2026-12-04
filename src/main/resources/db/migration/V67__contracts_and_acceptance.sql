ALTER TABLE collaboration ADD COLUMN contract_policy varchar(32) NOT NULL DEFAULT 'NONE'
  CHECK (contract_policy IN ('NONE','DOCUMENT_REQUIRED','VERIFIED_SIGNATURE_REQUIRED'));

CREATE TABLE collaboration_contract (
  id uuid PRIMARY KEY,
  collaboration_id uuid NOT NULL REFERENCES collaboration(id),
  proposal_id uuid NOT NULL REFERENCES cooperation_proposal(id),
  proposal_revision integer NOT NULL,
  locked_terms jsonb NOT NULL,
  extra_terms text NOT NULL DEFAULT '',
  document_version integer NOT NULL DEFAULT 1 CHECK (document_version > 0),
  state_version bigint NOT NULL DEFAULT 1 CHECK (state_version > 0),
  status text NOT NULL CHECK (status IN ('DRAFT','PENDING_BRAND','PENDING_CREATOR','SIGNED','EXTERNAL_UPLOADED','REVOKED','TERMINATED_RECORDED','SUPERSEDED')),
  signing_method text CHECK (signing_method IN ('PORTAL_OTP','GUEST_LINK_OTP','EXTERNAL_UPLOAD')),
  verification_level text CHECK (verification_level IN ('OTP_CONFIRMED','PROVIDER_VERIFIED','BRAND_UPLOADED_EXTERNAL')),
  creator_contact text,
  contact_source text CHECK (contact_source IN ('CREATOR_PORTAL','BRAND_PROVIDED_UNVERIFIED')),
  draft_key text NOT NULL,
  draft_sha256 char(64) NOT NULL,
  final_key text,
  final_sha256 char(64),
  termination_reason text,
  created_at timestamptz NOT NULL DEFAULT now(),
  CHECK ((final_key IS NULL) = (final_sha256 IS NULL)),
  CHECK (status <> 'EXTERNAL_UPLOADED' OR (verification_level IS NOT DISTINCT FROM 'BRAND_UPLOADED_EXTERNAL' AND final_key IS NOT NULL)),
  CHECK (status <> 'SIGNED' OR (verification_level IS NOT NULL AND verification_level IN ('OTP_CONFIRMED','PROVIDER_VERIFIED') AND final_key IS NOT NULL))
);
CREATE UNIQUE INDEX collaboration_contract_effective ON collaboration_contract(collaboration_id)
  WHERE status NOT IN ('REVOKED','TERMINATED_RECORDED','SUPERSEDED');

CREATE VIEW effective_collaboration_contract AS
  SELECT * FROM collaboration_contract
  WHERE status NOT IN ('REVOKED','TERMINATED_RECORDED','SUPERSEDED');

CREATE TABLE contract_party_signature (
  id uuid PRIMARY KEY,
  contract_id uuid NOT NULL REFERENCES collaboration_contract(id),
  version integer NOT NULL,
  party_role text NOT NULL CHECK (party_role IN ('BRAND','CREATOR')),
  signer_contact text NOT NULL,
  contact_source text NOT NULL,
  draft_sha256 char(64) NOT NULL,
  otp_hmac bytea,
  otp_sent_at timestamptz,
  otp_expires_at timestamptz,
  failed_attempts integer NOT NULL DEFAULT 0,
  locked_until timestamptz,
  used_at timestamptz,
  signed_at timestamptz,
  UNIQUE(contract_id,version,party_role)
);
CREATE TABLE contract_guest_token (
  token_hash char(64) PRIMARY KEY,
  contract_id uuid NOT NULL REFERENCES collaboration_contract(id),
  version integer NOT NULL,
  purpose text NOT NULL CHECK (purpose IN ('INVITATION','VERIFIED_SESSION')),
  expires_at timestamptz NOT NULL,
  sign_key_hash char(64),
  sign_expected_version bigint,
  revoked_at timestamptz
);
CREATE TABLE acceptance_certificate (
  id uuid PRIMARY KEY,
  collaboration_id uuid NOT NULL UNIQUE REFERENCES collaboration(id),
  contract_id uuid REFERENCES collaboration_contract(id),
  file_key text NOT NULL,
  sha256 char(64) NOT NULL,
  issued_at timestamptz NOT NULL DEFAULT now()
);
