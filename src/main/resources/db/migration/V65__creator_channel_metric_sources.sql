ALTER TABLE creator_channel_metric
    ADD COLUMN followers_source varchar(20) CHECK (followers_source IN ('PLATFORM_API','CRAWLER')),
    ADD COLUMN views_source varchar(20) CHECK (views_source IN ('PLATFORM_API','CRAWLER'));

UPDATE creator_channel_metric
SET followers_source = CASE WHEN followers IS NOT NULL THEN 'PLATFORM_API' END,
    views_source = CASE WHEN avg_views IS NOT NULL THEN 'PLATFORM_API' END;
