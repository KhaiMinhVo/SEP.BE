CREATE TABLE collaboration_submission_comment (
    id uuid PRIMARY KEY,
    submission_id uuid NOT NULL REFERENCES collaboration_submission(id) ON DELETE CASCADE,
    actor_id uuid NOT NULL REFERENCES "user"(id),
    actor_role varchar(20) NOT NULL CHECK (actor_role IN ('BRAND', 'CREATOR')),
    timestamp_seconds integer NOT NULL CHECK (timestamp_seconds >= 0 AND timestamp_seconds <= 86400),
    content varchar(2000) NOT NULL,
    created_at timestamptz NOT NULL
);

CREATE INDEX idx_collaboration_submission_comment_submission
    ON collaboration_submission_comment (submission_id, timestamp_seconds ASC, created_at ASC);

