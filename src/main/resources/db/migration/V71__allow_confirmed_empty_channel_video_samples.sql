ALTER TABLE creator_channel_metric
    DROP CONSTRAINT creator_channel_metric_views_count_check,
    ADD CONSTRAINT creator_channel_metric_views_count_check CHECK (views_count BETWEEN 0 AND 5);
