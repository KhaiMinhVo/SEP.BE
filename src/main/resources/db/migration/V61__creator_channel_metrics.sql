CREATE TABLE creator_metric_sync (
    id uuid PRIMARY KEY,
    creator_id uuid NOT NULL REFERENCES creator(id) ON DELETE CASCADE,
    user_id uuid NOT NULL REFERENCES "user"(id) ON DELETE CASCADE,
    master_id uuid NOT NULL REFERENCES creator_master(id) ON DELETE CASCADE,
    auth_session_id uuid NOT NULL REFERENCES auth_session(id) ON DELETE CASCADE,
    auth_version bigint NOT NULL,
    authorized_at timestamp NOT NULL,
    platform varchar(16) NOT NULL,
    external_id varchar(255) NOT NULL,
    state_hash varchar(64) NOT NULL UNIQUE,
    browser_hash varchar(64) NOT NULL,
    expires_at timestamptz NOT NULL,
    status varchar(20) NOT NULL CHECK (status IN ('NEW','EXCHANGING','COMPLETED','FAILED')),
    failure varchar(24)
);

CREATE INDEX creator_metric_sync_expiry ON creator_metric_sync (expires_at);
CREATE INDEX creator_metric_sync_channel ON creator_metric_sync (creator_id);

CREATE TABLE creator_channel_metric (
    creator_id uuid PRIMARY KEY REFERENCES creator(id) ON DELETE CASCADE,
    master_id uuid NOT NULL REFERENCES creator_master(id) ON DELETE CASCADE,
    authorized_at timestamp NOT NULL,
    followers bigint CHECK (followers >= 0),
    followers_at timestamptz,
    followers_status varchar(24) NOT NULL,
    avg_views numeric(24,2) CHECK (avg_views >= 0),
    views_count integer CHECK (views_count BETWEEN 1 AND 5),
    views_at timestamptz,
    views_status varchar(24) NOT NULL,
    attempted_at timestamptz NOT NULL
);
