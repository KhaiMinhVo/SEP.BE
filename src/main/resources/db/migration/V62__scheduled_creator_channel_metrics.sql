DROP TABLE creator_metric_sync;

CREATE TABLE creator_channel_metric_grant (
    creator_id uuid PRIMARY KEY REFERENCES creator(id) ON DELETE CASCADE,
    master_id uuid NOT NULL REFERENCES creator_master(id) ON DELETE CASCADE,
    authorized_at timestamp NOT NULL,
    revision uuid NOT NULL,
    credential text,
    next_run timestamptz,
    lease_id uuid,
    lease_until timestamptz,
    failures integer NOT NULL DEFAULT 0,
    status varchar(24) NOT NULL CHECK (status IN ('PENDING','ACTIVE','REAUTH_REQUIRED'))
);

CREATE INDEX creator_metric_grant_due ON creator_channel_metric_grant (next_run)
    WHERE next_run IS NOT NULL;
