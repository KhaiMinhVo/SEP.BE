-- Existing attempts retain the signing policy under which they were created.
ALTER TABLE cooperation_econtract_attempt ADD COLUMN otp_required boolean NOT NULL DEFAULT false;
ALTER TABLE cooperation_econtract_attempt ALTER COLUMN otp_required SET DEFAULT true;

CREATE TABLE cooperation_econtract_otp (
  id uuid PRIMARY KEY,
  attempt_id uuid NOT NULL REFERENCES cooperation_econtract_attempt(id) ON DELETE CASCADE,
  user_id uuid NOT NULL REFERENCES "user"(id),
  party_role text NOT NULL CHECK (party_role IN ('BRAND','CREATOR')),
  otp_hmac bytea,
  otp_sent_at timestamptz,
  otp_expires_at timestamptz,
  failed_attempts integer NOT NULL DEFAULT 0,
  locked_until timestamptz,
  verified_at timestamptz,
  send_count integer NOT NULL DEFAULT 0,
  send_window_started_at timestamptz,
  send_history timestamptz[] NOT NULL DEFAULT '{}',
  delivery text NOT NULL DEFAULT 'FAILED' CHECK (delivery IN ('SENDING','SENT','FAILED')),
  UNIQUE (attempt_id, party_role)
);
