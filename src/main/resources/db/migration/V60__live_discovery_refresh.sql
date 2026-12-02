-- Each discovery request owns a durable crawler job; polling survives API restarts.
CREATE TABLE discovery_live_request (
    id uuid PRIMARY KEY,
    campaign_id uuid NOT NULL REFERENCES campaign(id),
    actor_id uuid NOT NULL REFERENCES "user"(id),
    parameters jsonb NOT NULL,
    targets jsonb NOT NULL,
    inactive_days integer NOT NULL CHECK (inactive_days > 0),
    crawler_task_id varchar(40),
    status varchar(20) NOT NULL CHECK (status IN ('RESERVED','QUEUED','COMPLETED','FAILED')),
    result jsonb,
    checks jsonb,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at timestamptz
);
CREATE INDEX ix_discovery_live_owner ON discovery_live_request(actor_id, created_at DESC);
