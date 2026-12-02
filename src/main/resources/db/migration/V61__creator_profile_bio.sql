-- Preserve the platform profile bio separately from summaries of recent posts.
-- Historical summaries cannot safely be backfilled as profile biographies.
ALTER TABLE public_creator_metric ADD COLUMN bio text;
