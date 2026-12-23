package com.influencermatch.backend.creator.repository;

/** Shared by discovery retrieval and quality-review impact verification (aliases c, m). */
public final class CreatorDiscoveryEligibility {
  private CreatorDiscoveryEligibility() {}
  public static final String SCREENED = """
      NOT EXISTS (SELECT 1 FROM creator_screening_status screening
                  WHERE screening.creator_id=c.id AND screening.state IN ('BLOCKED','HELD'))
      """;
  public static final String SQL = """
      c.discovery_hidden = false
      AND m.creator_type IN ('KOL', 'KOC') AND m.freshness_status IN ('FRESH', 'STALE')
      AND (m.quality_reviewed_at IS NOT NULL OR (
        (m.data_confidence IS NULL OR m.data_confidence >= :#{T(com.influencermatch.backend.discovery.service.CreatorDiscoveryContract).DEFINITION.minDataConfidence()})
        AND ((NULLIF(BTRIM(m.niche), '') IS NOT NULL AND UPPER(BTRIM(m.niche)) <> 'UNKNOWN')
          OR (NULLIF(BTRIM(m.category), '') IS NOT NULL AND UPPER(BTRIM(m.category)) NOT IN ('UNKNOWN', 'GENERAL')))))
      AND m.id = (SELECT latest.id FROM public_creator_metric latest
                  WHERE latest.creator_id = c.id ORDER BY latest.collected_at DESC, latest.id DESC LIMIT 1)
      """ + " AND " + SCREENED;
}
