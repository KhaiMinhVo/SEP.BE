CREATE TABLE ai_usage (
  id BIGSERIAL PRIMARY KEY,
  created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
  provider VARCHAR(32) NOT NULL,
  model VARCHAR(128) NOT NULL,
  feature VARCHAR(64) NOT NULL,
  prompt_tokens BIGINT NOT NULL DEFAULT 0,
  output_tokens BIGINT NOT NULL DEFAULT 0,
  total_tokens BIGINT NOT NULL DEFAULT 0,
  token_count_available BOOLEAN NOT NULL DEFAULT FALSE
);
CREATE INDEX idx_ai_usage_created_at ON ai_usage(created_at);
