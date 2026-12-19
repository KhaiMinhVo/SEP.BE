CREATE TABLE IF NOT EXISTS support_request (
    id UUID PRIMARY KEY,
    requester_id UUID NOT NULL,
    requester_role VARCHAR(32) NOT NULL,
    requester_email VARCHAR(255),
    category VARCHAR(64) NOT NULL,
    subject VARCHAR(200) NOT NULL,
    description TEXT NOT NULL,
    campaign_id UUID,
    entity_type VARCHAR(64),
    entity_id VARCHAR(128),
    status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    email_delivery_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    email_error VARCHAR(500),
    admin_notification_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    admin_response TEXT,
    idempotency_key VARCHAR(128),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    resolved_at TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_support_request_requester ON support_request (requester_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_support_request_status ON support_request (status, created_at DESC);
CREATE UNIQUE INDEX IF NOT EXISTS uq_support_request_idempotency
    ON support_request (requester_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;
