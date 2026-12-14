ALTER TABLE cooperation_deal ADD COLUMN econtract_invitation boolean NOT NULL DEFAULT false;

ALTER TABLE collaboration_contract DROP CONSTRAINT collaboration_contract_signing_method_check,
  ADD CONSTRAINT collaboration_contract_signing_method_check
    CHECK (signing_method IN ('PORTAL_OTP','GUEST_LINK_OTP','EXTERNAL_UPLOAD','HAND_SIGNED','ECONTRACT'));

CREATE TABLE cooperation_econtract (
  collaboration_id uuid PRIMARY KEY REFERENCES collaboration(id),
  proposal_id uuid NOT NULL REFERENCES cooperation_proposal(id),
  brand_fields jsonb NOT NULL DEFAULT '{}',
  creator_fields jsonb NOT NULL DEFAULT '{}',
  revision bigint NOT NULL DEFAULT 1,
  current_attempt uuid
);

CREATE TABLE cooperation_econtract_attempt (
  id uuid PRIMARY KEY,
  collaboration_id uuid NOT NULL REFERENCES cooperation_econtract(collaboration_id),
  revision bigint NOT NULL,
  state text NOT NULL CHECK (state IN ('PREPARING','DRAFT','SUBMITTING','SIGNING','COMPLETED','VOIDED','FAILED','SUPERSEDED')),
  provider_id text UNIQUE,
  provider_data jsonb NOT NULL,
  preview_sha256 char(64),
  original_pdf_key uuid,
  released boolean NOT NULL DEFAULT false,
  audit_trail jsonb,
  created_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE cooperation_econtract ADD FOREIGN KEY (current_attempt) REFERENCES cooperation_econtract_attempt(id);

CREATE TABLE cooperation_econtract_event (
  event_id text PRIMARY KEY,
  processed_at timestamptz NOT NULL DEFAULT now()
);
