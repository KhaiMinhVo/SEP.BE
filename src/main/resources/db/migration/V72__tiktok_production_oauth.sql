ALTER TABLE tiktok_oauth_session
    ADD COLUMN environment VARCHAR(16) NOT NULL DEFAULT 'SANDBOX'
    CHECK (environment IN ('SANDBOX', 'PRODUCTION'));

ALTER TABLE tiktok_account_binding DROP CONSTRAINT tiktok_account_binding_environment_check;
ALTER TABLE tiktok_account_binding ADD CONSTRAINT tiktok_account_binding_environment_check
    CHECK (environment IN ('SANDBOX', 'PRODUCTION'));

CREATE OR REPLACE VIEW creator_identity_catalog_state AS
SELECT c.id AS creator_id,
 CASE WHEN c.source_type<>'AUTHORIZED' OR c.master_id IS NULL OR m.status<>'ACTIVE'
 OR u.role<>'CREATOR' OR u.status<>'ACTIVE' OR NOT u.email_verified THEN 'UNVERIFIED'
 WHEN EXISTS (SELECT 1 FROM creator_effective_identity_evidence e
 WHERE e.creator_id=c.id AND e.owner_id=m.user_id AND e.verified_at IS NOT NULL AND e.status='ACTIVE'
 AND ((e.source='CREATOR_CLAIM' AND e.method='MANUAL_REVIEW')
 OR (e.method='META_OAUTH' AND c.platform IN ('FACEBOOK','INSTAGRAM'))
 OR (e.method='INSTAGRAM_OAUTH' AND c.platform='INSTAGRAM')
 OR (e.method IN ('TIKTOK_OAUTH_SANDBOX','TIKTOK_OAUTH_PRODUCTION') AND c.platform='TIKTOK'))) THEN 'VERIFIED'
 ELSE COALESCE((SELECT CASE WHEN e.status<>'ACTIVE' THEN 'UNVERIFIED'
 WHEN e.method LIKE '%MOCK%' THEN 'SIMULATED' ELSE 'LEGACY_UNVERIFIED' END
 FROM creator_effective_identity_evidence e WHERE e.creator_id=c.id AND e.owner_id=m.user_id
 AND e.verified_at IS NOT NULL ORDER BY e.verified_at DESC,(e.status<>'ACTIVE') DESC,e.source DESC,e.method DESC LIMIT 1),
 'LEGACY_UNVERIFIED') END::text AS verification_status
FROM creator c LEFT JOIN creator_master m ON m.id=c.master_id LEFT JOIN "user" u ON u.id=m.user_id;
