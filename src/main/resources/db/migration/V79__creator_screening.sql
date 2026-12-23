-- Screening belongs to the channel, independently of individual metric approvals.
CREATE TABLE creator_screening (
    creator_id uuid PRIMARY KEY REFERENCES creator(id) ON DELETE CASCADE,
    decision varchar(10) NOT NULL CHECK (decision IN ('BLOCK', 'CLEAR')),
    evidence_key text NOT NULL,
    reason varchar(255) NOT NULL,
    revision bigint NOT NULL,
    decided_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_screening_recent_posts
    ON post (creator_id, posted_at DESC NULLS LAST, platform_post_id DESC);

CREATE VIEW creator_screening_status AS
WITH signals AS (
    SELECT c.id AS creator_id, c.platform, c.user_name, c.display_name, c.profile_url, m.bio,
        lower(concat_ws(' ', c.user_name, c.display_name)) ~ '(shop|store|boutique|cửa hàng|gian hàng|siêu thị|nhà phân phối)' AS store_name,
        lower(coalesce(m.bio,'')) ~ '(cửa hàng chính thức|gian hàng chính hãng|official store|chuyên (bán|sỉ|phân phối)|tổng kho|bán sỉ|sỉ và lẻ|sỉ lẻ|nhà phân phối)' AS store_bio,
        lower(coalesce(m.bio,'')) ~ terms.pattern AS orders,
        posts.sales, posts.sample, posts.captions
    FROM creator c
    LEFT JOIN LATERAL (
        SELECT bio FROM public_creator_metric WHERE creator_id=c.id
        ORDER BY collected_at DESC, id DESC LIMIT 1
    ) m ON true
    CROSS JOIN (VALUES ('(chốt đơn|đặt hàng qua|inbox (để )?(mua|đặt|chốt)|nhận đơn|ship cod|ship toàn quốc|giao hàng toàn quốc|hotline đặt hàng|mua sỉ|giá sỉ)')) terms(pattern)
    CROSS JOIN LATERAL (
        SELECT count(DISTINCT lower(trim(p.caption))) AS sales, min(left(p.caption, 240)) AS sample,
            string_agg(DISTINCT p.caption, ' ' ORDER BY p.caption) AS captions
        FROM (SELECT caption FROM post WHERE creator_id=c.id
              ORDER BY posted_at DESC NULLS LAST, platform_post_id DESC LIMIT 10) p
        WHERE lower(p.caption) ~ terms.pattern
    ) posts
), evidence AS (
    SELECT s.*, md5(jsonb_build_array(platform,user_name,display_name,bio,captions)::text) AS evidence_key
    FROM signals s
)
SELECT e.creator_id, e.platform, e.user_name, e.display_name, e.profile_url, e.bio,
       e.store_name, e.store_bio, e.orders, e.sales, e.sample, e.evidence_key,
       coalesce(d.revision,0) AS revision, d.reason, d.decided_at,
       CASE WHEN d.decision='BLOCK' THEN 'BLOCKED'
            WHEN d.decision='CLEAR' AND d.evidence_key=e.evidence_key THEN 'CLEARED'
            WHEN (store_bio AND (store_name OR orders)) OR
                 (sales >= 2 AND (store_name OR store_bio OR orders)) THEN 'HELD'
            WHEN store_name OR store_bio OR orders OR sales >= 2 THEN 'SUSPECT'
            ELSE 'NORMAL' END AS state
FROM evidence e LEFT JOIN creator_screening d ON d.creator_id=e.creator_id;
