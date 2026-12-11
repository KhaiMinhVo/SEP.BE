package com.influencermatch.backend.discovery.dto;

/**
 * Internal query scope for Campaign Discovery.
 * - CAMPAIGN_MATCHED: strict campaign criteria (Stage 0).
 * - CAMPAIGN_EXPANDED: progressive relaxation of campaign preferences (Stages 1-3).
 * - SYSTEM_WIDE: all eligible creators across the system filtered only by Brand UI controls.
 */
public enum DiscoveryScope {
    CAMPAIGN_MATCHED,
    CAMPAIGN_EXPANDED,
    SYSTEM_WIDE
}
