CREATE TABLE IF NOT EXISTS market_fee_benchmark (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  platform VARCHAR(32) NOT NULL,
  content_type VARCHAR(64) NOT NULL,
  follower_min BIGINT NOT NULL,
  follower_max BIGINT,
  min_vnd BIGINT NOT NULL,
  max_vnd BIGINT NOT NULL,
  source_name VARCHAR(200) NOT NULL,
  source_url VARCHAR(500),
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  is_active BOOLEAN NOT NULL DEFAULT TRUE,
  benchmark_level VARCHAR(16) NOT NULL DEFAULT 'SPECIFIC',
  CONSTRAINT chk_market_fee_benchmark_bounds CHECK (
    min_vnd > 0
    AND max_vnd >= min_vnd
    AND follower_min >= 0
    AND (follower_max IS NULL OR follower_max >= follower_min)
  ),
  CONSTRAINT chk_market_fee_benchmark_level CHECK (
    benchmark_level IN ('SPECIFIC', 'GENERAL')
  )
);

CREATE INDEX IF NOT EXISTS idx_market_fee_benchmark_lookup
  ON market_fee_benchmark (is_active, benchmark_level, platform, content_type, follower_min);

-- 1. SPECIFIC Vietnamese TikTok KOL/KOC benchmark records
-- Primary source: REVU Vietnam (published 2025-03-07, retrieved 2026-12-17): https://blog.vn.revu.net/bao-gia-kol-tiktok/
-- Corroborating general reference: TCC Agency (published 2026-02-24, retrieved 2026-12-17): https://tcc-agency.com/booking-kol-koc/
-- Scope & exclusions: non-binding reference for 1 short-form TikTok video; excludes Spark Ads / whitelisting, exclusivity, VAT, and complex studio production.

INSERT INTO market_fee_benchmark (
  platform, content_type, follower_min, follower_max, min_vnd, max_vnd,
  source_name, source_url, updated_at, is_active, benchmark_level
)
SELECT
  'TIKTOK', 'VIDEO', 40000, 50000, 500000, 1000000,
  'REVU Vietnam - Bao gia KOL TikTok 2025 (pub. 2025-03-07, retr. 2026-12-17; excludes ads/exclusivity/VAT)',
  'https://blog.vn.revu.net/bao-gia-kol-tiktok/',
  CURRENT_TIMESTAMP, TRUE, 'SPECIFIC'
WHERE NOT EXISTS (
  SELECT 1 FROM market_fee_benchmark
  WHERE benchmark_level = 'SPECIFIC' AND platform = 'TIKTOK' AND content_type = 'VIDEO'
    AND follower_min = 40000 AND follower_max = 50000
);

INSERT INTO market_fee_benchmark (
  platform, content_type, follower_min, follower_max, min_vnd, max_vnd,
  source_name, source_url, updated_at, is_active, benchmark_level
)
SELECT
  'TIKTOK', 'VIDEO', 100000, 300000, 1000000, 3000000,
  'REVU Vietnam - Bao gia KOL TikTok 2025 (pub. 2025-03-07, retr. 2026-12-17; excludes ads/exclusivity/VAT)',
  'https://blog.vn.revu.net/bao-gia-kol-tiktok/',
  CURRENT_TIMESTAMP, TRUE, 'SPECIFIC'
WHERE NOT EXISTS (
  SELECT 1 FROM market_fee_benchmark
  WHERE benchmark_level = 'SPECIFIC' AND platform = 'TIKTOK' AND content_type = 'VIDEO'
    AND follower_min = 100000 AND follower_max = 300000
);

-- 2. GENERAL cross-platform Vietnamese market references (LOW confidence, informational by default in Budget Optimizer)
-- Source: REVU Vietnam - "Gia Book KOL 2026: Bang gia 1000+ KOL tai Viet Nam Moi Nhat" (published 2025-08-27, retrieved 2026-12-17)
-- Source URL: https://blog.vn.revu.net/gia-book-kol/
-- Exclusions: Applied only to standard single content (VIDEO/LONG_VIDEO/POST/STORY); never applied to LIVESTREAM, COMBO, or complex production.

INSERT INTO market_fee_benchmark (
  platform, content_type, follower_min, follower_max, min_vnd, max_vnd,
  source_name, source_url, updated_at, is_active, benchmark_level
)
SELECT
  'ALL', 'GENERAL_SINGLE_CONTENT', 1000, 10000, 1000000, 5000000,
  'REVU Vietnam - Bang gia booking KOL chung 2025 (pub. 2025-08-27, retr. 2026-12-17; cross-platform general reference, excludes livestream/ads/VAT)',
  'https://blog.vn.revu.net/gia-book-kol/',
  CURRENT_TIMESTAMP, TRUE, 'GENERAL'
WHERE NOT EXISTS (
  SELECT 1 FROM market_fee_benchmark
  WHERE benchmark_level = 'GENERAL' AND platform = 'ALL' AND content_type = 'GENERAL_SINGLE_CONTENT'
    AND follower_min = 1000 AND follower_max = 10000
);

INSERT INTO market_fee_benchmark (
  platform, content_type, follower_min, follower_max, min_vnd, max_vnd,
  source_name, source_url, updated_at, is_active, benchmark_level
)
SELECT
  'ALL', 'GENERAL_SINGLE_CONTENT', 10001, 50000, 5000000, 10000000,
  'REVU Vietnam - Bang gia booking KOL chung 2025 (pub. 2025-08-27, retr. 2026-12-17; cross-platform general reference, excludes livestream/ads/VAT)',
  'https://blog.vn.revu.net/gia-book-kol/',
  CURRENT_TIMESTAMP, TRUE, 'GENERAL'
WHERE NOT EXISTS (
  SELECT 1 FROM market_fee_benchmark
  WHERE benchmark_level = 'GENERAL' AND platform = 'ALL' AND content_type = 'GENERAL_SINGLE_CONTENT'
    AND follower_min = 10001 AND follower_max = 50000
);

INSERT INTO market_fee_benchmark (
  platform, content_type, follower_min, follower_max, min_vnd, max_vnd,
  source_name, source_url, updated_at, is_active, benchmark_level
)
SELECT
  'ALL', 'GENERAL_SINGLE_CONTENT', 50001, 100000, 10000000, 20000000,
  'REVU Vietnam - Bang gia booking KOL chung 2025 (pub. 2025-08-27, retr. 2026-12-17; cross-platform general reference, excludes livestream/ads/VAT)',
  'https://blog.vn.revu.net/gia-book-kol/',
  CURRENT_TIMESTAMP, TRUE, 'GENERAL'
WHERE NOT EXISTS (
  SELECT 1 FROM market_fee_benchmark
  WHERE benchmark_level = 'GENERAL' AND platform = 'ALL' AND content_type = 'GENERAL_SINGLE_CONTENT'
    AND follower_min = 50001 AND follower_max = 100000
);

INSERT INTO market_fee_benchmark (
  platform, content_type, follower_min, follower_max, min_vnd, max_vnd,
  source_name, source_url, updated_at, is_active, benchmark_level
)
SELECT
  'ALL', 'GENERAL_SINGLE_CONTENT', 100001, 500000, 20000000, 50000000,
  'REVU Vietnam - Bang gia booking KOL chung 2025 (pub. 2025-08-27, retr. 2026-12-17; cross-platform general reference, excludes livestream/ads/VAT)',
  'https://blog.vn.revu.net/gia-book-kol/',
  CURRENT_TIMESTAMP, TRUE, 'GENERAL'
WHERE NOT EXISTS (
  SELECT 1 FROM market_fee_benchmark
  WHERE benchmark_level = 'GENERAL' AND platform = 'ALL' AND content_type = 'GENERAL_SINGLE_CONTENT'
    AND follower_min = 100001 AND follower_max = 500000
);
