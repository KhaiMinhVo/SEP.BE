CREATE TABLE econtract_completion_mail (
  attempt_id uuid NOT NULL REFERENCES cooperation_econtract_attempt(id) ON DELETE CASCADE,
  signer_index integer NOT NULL CHECK (signer_index IN (0,1)),
  retries integer NOT NULL DEFAULT 0,
  next_try timestamptz NOT NULL DEFAULT now(),
  sent_at timestamptz,
  PRIMARY KEY (attempt_id, signer_index)
);
CREATE INDEX econtract_pending_mail ON econtract_completion_mail(next_try) WHERE sent_at IS NULL;
