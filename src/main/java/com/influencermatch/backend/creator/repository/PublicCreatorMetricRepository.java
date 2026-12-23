package com.influencermatch.backend.creator.repository;

import com.influencermatch.backend.creator.dto.CreatorListingProjection;
import com.influencermatch.backend.creator.dto.RecommendationCandidateProjection;
import com.influencermatch.backend.creator.model.PublicCreatorMetric;
import com.influencermatch.backend.discovery.dto.HybridDiscoveryCreatorProjection;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface PublicCreatorMetricRepository
    extends JpaRepository<PublicCreatorMetric, UUID>, JpaSpecificationExecutor<PublicCreatorMetric> {

  @Query(value = "SELECT creator_id FROM creator_screening_status WHERE state IN ('BLOCKED','HELD')", nativeQuery = true)
  List<UUID> screenedOutIds();

  @Query(value = """
      SELECT DISTINCT ON (m.creator_id)
          m.id AS id,
          m.followers AS followers,
          m.avg_views AS avgViews,
          m.avg_likes AS avgLikes,
          m.avg_comments AS avgComments,
          m.avg_shares AS avgShares,
          m.niche AS niche,
          m.category AS category,
          m.creator_type AS creatorType,
          m.engagement_rate AS engagementRate,
          m.freshness_status AS freshnessStatus,
          m.collected_at AS collectedAt,
          m.observed_at AS observedAt,
          c.id AS creatorId,
          c.user_name AS userName,
          c.display_name AS displayName,
          c.platform AS platform,
          c.avatar_url AS avatarUrl,
          c.profile_url AS profileUrl,
          c.source_type AS sourceType,
          COALESCE(c.source_type = 'AUTHORIZED' AND cm.user_id IS NOT NULL, false) AS verifiedByInfluencerMatch,
          c.authorized_at AS authorizedAt
      FROM public_creator_metric m
      JOIN creator c ON m.creator_id = c.id
      LEFT JOIN creator_master cm ON c.master_id = cm.id
      WHERE c.discovery_hidden = false
        AND NOT EXISTS (
            SELECT 1 FROM creator_screening_status s
            WHERE s.creator_id = c.id AND s.state IN ('BLOCKED', 'HELD')
        )
      ORDER BY m.creator_id, m.collected_at DESC, m.id DESC
      """, nativeQuery = true)
  List<CreatorListingProjection> findLatestVisibleForListing();

  @Query("""
      select m from PublicCreatorMetric m
      join fetch m.creator c
      left join fetch c.master master
      left join fetch master.user
      where c.discoveryHidden = false
      """)
  List<PublicCreatorMetric> findVisibleForListing();

  // Creator discovery uses observed AI/crawl labels, not the crawl configuration.
  @Query(value = """
      SELECT DISTINCT BTRIM(part) AS name
      FROM public_creator_metric metric
      CROSS JOIN LATERAL unnest(string_to_array(metric.niche, ',')) AS part
      WHERE BTRIM(part) <> '' AND UPPER(BTRIM(part)) NOT IN ('UNKNOWN', 'GENERAL')
      ORDER BY name
      """, nativeQuery = true)
  List<String> findDistinctNicheNames();

  @Query(value = """
      SELECT * FROM public_creator_metric WHERE creator_id=:creatorId
      ORDER BY collected_at DESC, id DESC LIMIT 1
      """, nativeQuery = true)
  Optional<PublicCreatorMetric> findByCreatorId(@Param("creatorId") UUID creatorId);

  boolean existsByCreatorIdAndCrawlRunId(UUID creatorId, String crawlRunId);

  @Query(value="""
      SELECT DISTINCT ON (m.creator_id) m.* FROM public_creator_metric m
      WHERE m.creator_id IN (:ids) ORDER BY m.creator_id, m.collected_at DESC, m.id DESC
      """, nativeQuery=true)
  List<PublicCreatorMetric> latestForCreators(@Param("ids") java.util.Collection<UUID> ids);

  // Both endpoints use the same eligibility, latest snapshot, ranking and master grouping.
  String DISCOVERY_CTES = """
      WITH eligible AS (
          SELECT m.id, c.id AS creatorId, c.master_id AS masterId,
                 COALESCE(cm.canonical_name, c.display_name, c.user_name) AS displayName,
                 c.platform, c.location, c.user_name AS userName, c.avatar_url AS avatarUrl,
                 c.profile_url AS profileUrl, m.followers, m.avg_views AS avgViews,
                 m.avg_likes AS avgLikes, m.niche, m.category,
                 m.freshness_status AS freshnessStatus, m.collected_at AS collectedAt,
                 m.observed_at AS observedAt,
                 m.engagement_rate AS engagementRate, m.content_summary AS contentSummary, m.bio AS bio,
                 to_tsvector('simple', COALESCE(m.content_summary, '') || ' ' || COALESCE(m.niche, ''))
                     || post_evidence.search_vector AS contentVector,
                 post_evidence.topicConsistency,
                 CASE WHEN c.master_id IS NOT NULL THEN 'LINKED_PROFILE' ELSE 'PUBLIC_PROFILE' END AS claimStatus,
                 COALESCE('MASTER:' || c.master_id::text, 'ACCOUNT:' || c.id::text) AS groupKey,
                 ts_rank(COALESCE(m.search_vector, ''::tsvector) || post_evidence.search_vector || to_tsvector('simple', COALESCE(c.display_name, '') || ' ' || COALESCE(c.user_name, '')),
                     websearch_to_tsquery('simple', :keyword), 32) AS ftsScore,
                 m.actual_fee AS actualFee,
                 COALESCE(m.actual_fee, (
                   COALESCE(m.estimated_fee_min, CASE
                     WHEN COALESCE(m.followers, 0) < 10000 THEN 200000 WHEN COALESCE(m.followers, 0) < 50000 THEN 1000000
                     WHEN COALESCE(m.followers, 0) < 100000 THEN 2500000 WHEN COALESCE(m.followers, 0) < 500000 THEN 5000000
                     WHEN COALESCE(m.followers, 0) < 1000000 THEN 15000000 ELSE 30000000 END)
                   + COALESCE(m.estimated_fee_max, CASE
                     WHEN COALESCE(m.followers, 0) < 10000 THEN 500000 WHEN COALESCE(m.followers, 0) < 50000 THEN 2500000
                     WHEN COALESCE(m.followers, 0) < 100000 THEN 5000000 WHEN COALESCE(m.followers, 0) < 500000 THEN 15000000
                     WHEN COALESCE(m.followers, 0) < 1000000 THEN 30000000 ELSE 60000000 END)) / 2.0) AS comparableFee
          FROM public_creator_metric m
          JOIN creator c ON m.creator_id = c.id
          LEFT JOIN creator_master cm ON c.master_id = cm.id
          LEFT JOIN LATERAL (
              SELECT to_tsvector('simple', COALESCE(string_agg(
                         regexp_replace(COALESCE(p.caption, ''), '#[^[:space:]#]+', ' ', 'g'), ' '), '')) AS search_vector,
                     COALESCE(AVG((SELECT COUNT(*)::double precision / GREATEST(cardinality(
                         tsvector_to_array(to_tsvector('simple', COALESCE(CAST(:#{#filters.relevanceQuery} AS text), '')))), 1)
                         FROM unnest(tsvector_to_array(to_tsvector('simple',
                             COALESCE(CAST(:#{#filters.relevanceQuery} AS text), '')))) AS term
                         WHERE to_tsvector('simple', regexp_replace(COALESCE(p.caption, ''),
                             '#[^[:space:]#]+', ' ', 'g')) @@ plainto_tsquery('simple', term))), 0.0) AS topicConsistency
              FROM post p WHERE p.creator_id = c.id
          ) post_evidence ON true
          WHERE
          """ + CreatorDiscoveryEligibility.SQL + """
            AND (:hasPlatforms = false OR c.platform IN (:platforms))
            AND (COALESCE(BTRIM(CAST(:#{#filters.platform} AS text)), '') = ''
                 OR UPPER(c.platform) = UPPER(BTRIM(CAST(:#{#filters.platform} AS text))))
            AND (:hasLocations = false OR LOWER(BTRIM(c.location)) IN (:locations))
            AND (:hasNiches = false OR LOWER(BTRIM(m.category)) IN (:niches)
                 OR EXISTS (SELECT 1 FROM unnest(string_to_array(COALESCE(m.niche, ''), ',')) AS part
                            WHERE LOWER(BTRIM(part)) IN (:niches)))
            AND (COALESCE(BTRIM(CAST(:#{#filters.niche} AS text)), '') = ''
                 OR LOWER(BTRIM(m.category)) IN (:uiNiches)
                 OR EXISTS (SELECT 1 FROM unnest(string_to_array(COALESCE(m.niche, ''), ',')) AS part
                            WHERE LOWER(BTRIM(part)) IN (:uiNiches)))
            AND (:#{#filters.taxonomyKeyword} = false
                 OR LOWER(BTRIM(m.category)) IN (:#{#filters.keywordNiches})
                 OR EXISTS (SELECT 1 FROM unnest(string_to_array(COALESCE(m.niche, ''), ',')) AS keyword_part
                            WHERE LOWER(BTRIM(keyword_part)) IN (:#{#filters.keywordNiches})))
            AND (CAST(:followerMin AS bigint) IS NULL OR m.followers >= :followerMin)
            AND (CAST(:followerMax AS bigint) IS NULL OR m.followers <= :followerMax)
            AND (COALESCE(BTRIM(CAST(:#{#filters.tier} AS text)), '') = ''
                 OR CASE UPPER(BTRIM(CAST(:#{#filters.tier} AS text)))
                     WHEN 'NANO' THEN m.followers < 10000
                     WHEN 'MICRO' THEN m.followers BETWEEN 10000 AND 99999
                     WHEN 'MACRO' THEN m.followers BETWEEN 100000 AND 999999
                     WHEN 'MEGA' THEN m.followers >= 1000000 ELSE false END)
            AND (CAST(:#{#filters.minEr} AS numeric) IS NULL OR m.engagement_rate >= :#{#filters.minEr})
            AND (CAST(:#{#filters.maxEr} AS numeric) IS NULL OR m.engagement_rate <= :#{#filters.maxEr})
            AND (CAST(:#{#filters.isClaimed} AS boolean) IS NULL
                 OR :#{#filters.isClaimed} = (c.source_type = 'AUTHORIZED' OR c.authorized_at IS NOT NULL))
            AND (:topicQuery = ''
                 OR (:#{#filters.similarityExpansion} = true AND (
                     (LOWER(BTRIM(m.category)) IN (:niches)
                         AND (COALESCE(UPPER(BTRIM(m.niche)), 'UNKNOWN') IN ('', 'UNKNOWN', 'GENERAL')
                              OR LOWER(BTRIM(m.niche)) IN (:topicNiches)))
                     OR EXISTS (SELECT 1 FROM unnest(string_to_array(COALESCE(m.niche, ''), ',')) AS related_part
                                WHERE LOWER(BTRIM(related_part)) IN (:topicNiches))))
                 OR (COALESCE(m.search_vector, ''::tsvector) || post_evidence.search_vector) @@ websearch_to_tsquery('simple', :topicQuery)
                 OR LOWER(BTRIM(m.category)) IN (:topicNiches)
                 OR EXISTS (SELECT 1 FROM unnest(string_to_array(COALESCE(m.niche, ''), ',')) AS topic_part
                            WHERE LOWER(BTRIM(topic_part)) IN (:topicNiches)))
            AND (COALESCE(BTRIM(CAST(:#{#filters.keyword} AS text)), '') = ''
                 OR :#{#filters.taxonomyKeyword} = true
                 OR (CAST(:queryVector AS text) IS NOT NULL AND c.embedding IS NOT NULL AND vector_norm(c.embedding) > 0
                     AND 1.0 - (c.embedding <=> CAST(CAST(:queryVector AS text) AS vector)) >= 0.5)
                 OR (COALESCE(m.search_vector, ''::tsvector) || post_evidence.search_vector || to_tsvector('simple', COALESCE(c.display_name, '') || ' ' || COALESCE(c.user_name, '')))
                     @@ websearch_to_tsquery('simple', CAST(:#{#filters.keyword} AS text)))
      ), filtered AS MATERIALIZED (
          SELECT * FROM eligible
          WHERE (CAST(:#{#filters.minFee} AS numeric) IS NULL OR comparableFee >= :#{#filters.minFee})
            AND (CAST(:#{#filters.maxFee} AS numeric) IS NULL OR comparableFee <= :#{#filters.maxFee})
      ), retrieved AS (
          SELECT f.*,
                 CASE WHEN CAST(:queryVector AS text) IS NOT NULL AND c.embedding IS NOT NULL
                           AND vector_norm(c.embedding) > 0
                      THEN 1.0 - (c.embedding <=> CAST(CAST(:queryVector AS text) AS vector))
                      ELSE NULL END AS semanticScore,
                 CASE WHEN CAST(:queryVector AS text) IS NULL THEN 'LEXICAL' ELSE 'VECTOR_HYBRID' END AS retrievalMethod
          FROM filtered f JOIN creator c ON c.id = f.creatorId
      ), term_weights AS (
          -- Rare campaign terms distinguish subtopics within the same broad category.
          SELECT term, LN(1.0 + (SELECT COUNT(*) FROM retrieved)::double precision /
              (1.0 + COUNT(*) FILTER (WHERE r.contentVector @@ plainto_tsquery('simple', term)))) AS weight
          FROM unnest(tsvector_to_array(to_tsvector('simple',
              COALESCE(CAST(:#{#filters.relevanceQuery} AS text), '')))) AS term
          LEFT JOIN retrieved r ON true GROUP BY term
      ), scored AS (
          SELECT r.*, COALESCE((SELECT SUM(weight) FILTER (
              WHERE r.contentVector @@ plainto_tsquery('simple', term)) / NULLIF(SUM(weight), 0)
              FROM term_weights), 0.0) AS contentScore
          FROM retrieved r
      ), ranked AS (
          SELECT *, CASE WHEN COALESCE(BTRIM(CAST(:#{#filters.relevanceQuery} AS text)), '') = ''
                    THEN CASE WHEN CAST(:queryVector AS text) IS NULL THEN ftsScore
                         ELSE 0.6 * COALESCE(GREATEST(0.0, semanticScore), 0.0) + 0.4 * ftsScore END
                    ELSE 0.15 * ftsScore + 0.15 * topicConsistency
                         + CASE WHEN CAST(:queryVector AS text) IS NULL THEN 0.7 * contentScore
                             ELSE 0.45 * contentScore + 0.25 * COALESCE(GREATEST(0.0, semanticScore), 0.0) END
                    END AS hybridScore
          FROM scored
      ), grouped AS (
          SELECT DISTINCT ON (groupKey) * FROM ranked
          ORDER BY groupKey, hybridScore DESC, followers DESC NULLS LAST, creatorId
      )
      """;

  // Discovery merges at most 50 candidates and computes its API total itself.
  // A Slice avoids rerunning the expensive evidence query just to count discarded matches.
  @Query(value = DISCOVERY_CTES + """
      SELECT * FROM grouped
      ORDER BY
        CASE WHEN UPPER(COALESCE(CAST(:#{#filters.sortBy} AS text), '')) = 'LOWEST_COMPARABLE_FEE'
             THEN CASE WHEN actualFee IS NULL THEN 1 ELSE 0 END END,
        CASE WHEN UPPER(COALESCE(CAST(:#{#filters.sortBy} AS text), '')) = 'LOWEST_COMPARABLE_FEE'
             THEN comparableFee END,
        hybridScore DESC, followers DESC NULLS LAST, creatorId
      """,
      nativeQuery = true)
  Slice<HybridDiscoveryCreatorProjection> searchDiscoveryCreators(
      @Param("hasPlatforms") boolean hasPlatforms, @Param("platforms") List<String> platforms,
      @Param("hasNiches") boolean hasNiches, @Param("niches") List<String> niches,
      @Param("followerMin") Long followerMin, @Param("followerMax") Long followerMax,
      @Param("keyword") String keyword, @Param("topicQuery") String topicQuery,
      @Param("queryVector") String queryVector,
      @Param("filters") com.influencermatch.backend.discovery.dto.DiscoverySearchRequest filters,
      @Param("hasLocations") boolean hasLocations, @Param("locations") List<String> locations,
      @Param("uiNiches") List<String> uiNiches,
      @Param("topicNiches") List<String> topicNiches,
      Pageable pageable);

  @Query(value = DISCOVERY_CTES + "SELECT COUNT(*) FROM grouped", nativeQuery = true)
  long countDiscoveryCreators(
      @Param("hasPlatforms") boolean hasPlatforms, @Param("platforms") List<String> platforms,
      @Param("hasNiches") boolean hasNiches, @Param("niches") List<String> niches,
      @Param("followerMin") Long followerMin, @Param("followerMax") Long followerMax,
      @Param("keyword") String keyword, @Param("topicQuery") String topicQuery,
      @Param("queryVector") String queryVector,
      @Param("filters") com.influencermatch.backend.discovery.dto.DiscoverySearchRequest filters,
      @Param("hasLocations") boolean hasLocations, @Param("locations") List<String> locations,
      @Param("uiNiches") List<String> uiNiches,
      @Param("topicNiches") List<String> topicNiches);

  @Query(
      value = """
          SELECT c.id AS creatorId,
                 c.master_id AS masterId,
                 c.platform AS platform,
                 c.display_name AS displayName,
                 c.user_name AS userName,
                 c.avatar_url AS avatarUrl,
                 m.id AS id,
                 m.followers AS followers,
                 m.avg_views AS avgViews,
                 m.avg_likes AS avgLikes,
                 m.engagement_rate AS engagementRate,
                 m.niche AS niche,
                 m.category AS category,
                 m.creator_type AS creatorType,
                 (1.0 - (c.embedding <=> CAST(:briefVector AS vector))) AS semanticScore
          FROM creator c
          JOIN public_creator_metric m ON c.id = m.creator_id
          WHERE c.discovery_hidden = false
            AND
          """ + CreatorDiscoveryEligibility.SCREENED + """
            AND (:hasExcludedIds = false OR c.id NOT IN (:excludedIds))
            AND (:hasPlatforms = false OR c.platform IN (:platforms))
            AND (:followerMin IS NULL OR m.followers >= :followerMin)
            AND (:followerMax IS NULL OR m.followers <= :followerMax)
            AND c.embedding IS NOT NULL
            AND m.id = (
                SELECT m2.id FROM public_creator_metric m2
                WHERE m2.creator_id = c.id
                ORDER BY m2.observed_at DESC NULLS LAST, m2.collected_at DESC, m2.id DESC
                LIMIT 1
            )
          ORDER BY c.embedding <=> CAST(:briefVector AS vector) ASC
          LIMIT :limit
          """,
      nativeQuery = true
  )
  List<RecommendationCandidateProjection> findTopCandidatesByEmbedding(
      @Param("briefVector") String briefVector,
      @Param("hasExcludedIds") boolean hasExcludedIds,
      @Param("excludedIds") Collection<UUID> excludedIds,
      @Param("hasPlatforms") boolean hasPlatforms,
      @Param("platforms") Collection<String> platforms,
      @Param("followerMin") Long followerMin,
      @Param("followerMax") Long followerMax,
      @Param("limit") int limit
  );

  @Query(
      value = """
          SELECT c.id AS creatorId,
                 c.master_id AS masterId,
                 c.platform AS platform,
                 c.display_name AS displayName,
                 c.user_name AS userName,
                 c.avatar_url AS avatarUrl,
                 m.id AS id,
                 m.followers AS followers,
                 m.avg_views AS avgViews,
                 m.avg_likes AS avgLikes,
                 m.engagement_rate AS engagementRate,
                 m.niche AS niche,
                 m.category AS category,
                 m.creator_type AS creatorType,
                 CASE 
                     WHEN c.embedding IS NOT NULL AND :briefVector IS NOT NULL AND vector_norm(c.embedding) > 0
                     THEN (1.0 - (c.embedding <=> CAST(:briefVector AS vector)))
                     ELSE NULL
                 END AS semanticScore
          FROM creator c
          JOIN shortlist_item s ON s.creator_id = c.id
          LEFT JOIN public_creator_metric m ON m.id = (
              SELECT m2.id FROM public_creator_metric m2
              WHERE m2.creator_id = c.id
              ORDER BY m2.collected_at DESC, m2.id DESC
              LIMIT 1
          )
          WHERE c.discovery_hidden = false AND s.campaign_id = :campaignId
            AND
          """ + CreatorDiscoveryEligibility.SCREENED + """
            AND s.status != 'REMOVED'
            AND (m.id IS NULL OR (m.creator_type IN ('KOL', 'KOC') AND m.freshness_status IN ('FRESH', 'STALE')))
            AND (m.id IS NULL OR m.quality_reviewed_at IS NOT NULL OR (
              (m.data_confidence IS NULL OR m.data_confidence >= :#{T(com.influencermatch.backend.discovery.service.CreatorDiscoveryContract).DEFINITION.minDataConfidence()})
              AND NULLIF(BTRIM(m.niche), '') IS NOT NULL AND UPPER(BTRIM(m.niche)) <> 'UNKNOWN'))
            AND (:hasExcludedIds = false OR c.id NOT IN (:excludedIds))
          ORDER BY semanticScore DESC NULLS LAST, c.id
          """,
      nativeQuery = true
  )
  List<RecommendationCandidateProjection> findCandidatesByShortlist(
      @Param("campaignId") UUID campaignId,
      @Param("briefVector") String briefVector,
      @Param("hasExcludedIds") boolean hasExcludedIds,
      @Param("excludedIds") Collection<UUID> excludedIds
  );
}
