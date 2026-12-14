ALTER TABLE cooperation_invitation ADD COLUMN expiration_reason varchar(32)
  CHECK (expiration_reason IS NULL OR (status = 'EXPIRED' AND expiration_reason = 'BUDGET_EXCEEDED'));

CREATE INDEX idx_cooperation_invitation_current
  ON cooperation_invitation(deal_id, proposal_revision, created_at DESC, id DESC);
