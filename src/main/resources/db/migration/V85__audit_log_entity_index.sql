CREATE INDEX IF NOT EXISTS idx_audit_log_entity_lookup
    ON audit_log (entity_type, entity_id, created_at DESC, id DESC);
