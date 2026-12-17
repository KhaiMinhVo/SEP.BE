ALTER TABLE cooperation_invitation
  ALTER COLUMN proposal_revision DROP NOT NULL;

ALTER TABLE cooperation_invitation
  ADD COLUMN IF NOT EXISTS kind VARCHAR(24) NOT NULL DEFAULT 'COLLABORATION_OFFER',
  ADD COLUMN IF NOT EXISTS message TEXT,
  ADD COLUMN IF NOT EXISTS response_note TEXT,
  ADD COLUMN IF NOT EXISTS responded_at TIMESTAMPTZ;

CREATE INDEX IF NOT EXISTS idx_cooperation_invitation_deal_kind
  ON cooperation_invitation(deal_id, kind, created_at DESC);
