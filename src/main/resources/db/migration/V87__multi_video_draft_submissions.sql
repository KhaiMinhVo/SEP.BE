CREATE TABLE IF NOT EXISTS collaboration_submission_video (
    id uuid PRIMARY KEY,
    submission_id uuid NOT NULL REFERENCES collaboration_submission(id) ON DELETE CASCADE,
    video_upload_id uuid NOT NULL UNIQUE REFERENCES collaboration_video_upload(id),
    sort_order integer NOT NULL CHECK (sort_order >= 0),
    created_at timestamptz NOT NULL,
    UNIQUE (submission_id, sort_order)
);

CREATE INDEX IF NOT EXISTS idx_collab_submission_video_submission
    ON collaboration_submission_video (submission_id, sort_order ASC);

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_trigger
        WHERE tgname = 'immutable_submission_video'
    ) THEN
        CREATE TRIGGER immutable_submission_video
            BEFORE UPDATE OR DELETE ON collaboration_submission_video
            FOR EACH ROW EXECUTE FUNCTION execution_immutable();
    END IF;
END $$;

INSERT INTO collaboration_submission_video (id, submission_id, video_upload_id, sort_order, created_at)
SELECT gen_random_uuid(), s.id, s.video_upload_id, 0, s.created_at
FROM collaboration_submission s
WHERE s.video_upload_id IS NOT NULL
ON CONFLICT (video_upload_id) DO NOTHING;

ALTER TABLE collaboration_submission
    ADD COLUMN IF NOT EXISTS draft_urls jsonb;

ALTER TABLE collaboration_submission_comment
    ADD COLUMN IF NOT EXISTS video_index integer NOT NULL DEFAULT 0 CHECK (video_index >= 0);

