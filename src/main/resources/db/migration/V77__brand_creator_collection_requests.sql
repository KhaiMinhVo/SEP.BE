CREATE TABLE creator_collection_request (
    id uuid PRIMARY KEY,
    brand_profile_id uuid NOT NULL REFERENCES brand_profile(id),
    campaign_id uuid NOT NULL REFERENCES campaign(id),
    creator_id uuid REFERENCES creator(id),
    platform varchar(32) NOT NULL,
    username varchar(255) NOT NULL,
    task_id varchar(100),
    status varchar(32) NOT NULL CHECK (status IN (
        'RESERVED','QUEUED','COLLECTING','FOUND','FAILED','DISPATCH_FAILED'
    )),
    requested_at timestamptz NOT NULL,
    dispatched_at timestamptz,
    completed_at timestamptz,
    shortlist_added boolean NOT NULL DEFAULT false
);

CREATE INDEX ix_creator_collection_campaign
    ON creator_collection_request(brand_profile_id, campaign_id, requested_at DESC);
CREATE INDEX ix_creator_collection_identity
    ON creator_collection_request(brand_profile_id, platform, lower(username), requested_at DESC);
