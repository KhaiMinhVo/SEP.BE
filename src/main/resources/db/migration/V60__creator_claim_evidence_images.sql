CREATE TABLE creator_claim_evidence_image (
    id UUID PRIMARY KEY,
    claim_id UUID NOT NULL REFERENCES creator_claim(id) ON DELETE CASCADE,
    position SMALLINT NOT NULL CHECK (position BETWEEN 0 AND 4),
    content_type VARCHAR(16) NOT NULL CHECK (content_type IN ('image/png', 'image/jpeg')),
    content BYTEA NOT NULL CHECK (octet_length(content) BETWEEN 1 AND 5242880),
    UNIQUE (claim_id, position)
);
