package com.influencermatch.backend.discovery.service;

import com.influencermatch.backend.campaign.enums.CampaignStatus;
import com.influencermatch.backend.campaign.model.Campaign;
import com.influencermatch.backend.campaign.model.CampaignContext;
import com.influencermatch.backend.campaign.repository.CampaignContextRepository;
import com.influencermatch.backend.campaign.repository.CampaignRepository;
import com.influencermatch.backend.creator.client.AiServiceClient;
import com.influencermatch.backend.creator.repository.PublicCreatorMetricRepository;
import com.influencermatch.backend.discovery.dto.*;
import com.influencermatch.backend.exception.*;
import com.influencermatch.backend.security.permission.*;
import java.util.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Slf4j
public class CreatorDiscoveryService {
    private final CampaignRepository campaignRepository;
    private final CampaignContextRepository campaignContextRepository;
    private final PublicCreatorMetricRepository metricRepository;
    private final AiServiceClient aiServiceClient;

    public CreatorDiscoveryService(
            CampaignRepository campaignRepository,
            PublicCreatorMetricRepository metricRepository,
            AiServiceClient aiServiceClient) {
        this(campaignRepository, null, metricRepository, aiServiceClient);
    }

    @Autowired
    public CreatorDiscoveryService(
            CampaignRepository campaignRepository,
            CampaignContextRepository campaignContextRepository,
            PublicCreatorMetricRepository metricRepository,
            AiServiceClient aiServiceClient) {
        this.campaignRepository = campaignRepository;
        this.campaignContextRepository = campaignContextRepository;
        this.metricRepository = metricRepository;
        this.aiServiceClient = aiServiceClient;
    }

    @Transactional(readOnly = true)
    public Page<HybridDiscoveryCreatorProjection> discoverCreators(UUID campaignId, DiscoverySearchRequest req) {
        Permissions.require(Permission.SEARCH_CREATOR);
        Campaign campaign = campaignRepository.findById(campaignId)
            .orElseThrow(() -> new ResourceNotFoundException("Campaign", "id", campaignId));
        UUID actorId = Permissions.actor().getId();
        if (!campaign.getBrandProfile().getUser().getId().equals(actorId))
            throw new ForbiddenException("Campaign belongs to another brand");
        if (campaign.getStatus() == CampaignStatus.ARCHIVED || campaign.getStatus() == CampaignStatus.CLOSED)
            throw new ConflictException(ErrorCode.CAMPAIGN_CONTEXT_NOT_READY,
                "Cannot run discovery on an ARCHIVED campaign.");
        if (req == null) req = new DiscoverySearchRequest();
        // Never mutate UI filters or accept a client-controlled internal expansion mode.
        req = req.toBuilder().similarityExpansion(false).minimumDataConfidence(java.math.BigDecimal.valueOf(
            CreatorDiscoveryContract.DEFINITION.minDataConfidence())).taxonomyKeyword(false)
            .keywordNiches(List.of("__NONE__")).build();
        // Category names/codes entered in the search box use the same taxonomy as ingestion.
        if (CreatorDiscoveryContract.label(req.getKeyword()).isPresent()) {
            req.setTaxonomyKeyword(true);
            req.setKeywordNiches(DiscoveryNiches.expand(List.of(req.getKeyword())));
        }
        validate(req);
        int size = req.getSize() == null || req.getSize() < 1 ? 50 : Math.min(req.getSize(), 50);
        int page = req.getPage() == null || req.getPage() < 0 ? 0 : req.getPage();
        Pageable pageable = PageRequest.of(page, size);

        if (req.getScope() == DiscoveryScope.SYSTEM_WIDE) {
            return discoverSystemWide(campaign, req, pageable);
        }

        boolean hasPlatforms = campaign.getPlatforms() != null && !campaign.getPlatforms().isEmpty();
        var niches = DiscoveryNiches.expand(campaign.getNiches());
        boolean hasNiches = !niches.isEmpty();
        // An absent niche is not permission to return the entire catalogue. Require product
        // evidence in public content instead. A name is only a last resort for incomplete drafts.
        var productNiches = DiscoveryNiches.productNiches(campaign.getProductService(), campaign.getName());
        boolean hasCategoryContext = hasNiches || hasText(req.getNiche()) || req.isTaxonomyKeyword();
        boolean requiresProductEvidence = !hasCategoryContext || !productNiches.isEmpty();
        String topic = requiresProductEvidence
            ? firstText(campaign.getProductService(), campaign.getName(), campaign.getBrief()) : "";
        String productEvidenceQuery = DiscoveryNiches.productEvidenceQuery(campaign.getProductService(), campaign.getName());
        if (requiresProductEvidence && !productEvidenceQuery.isBlank()) topic = productEvidenceQuery;
        if (!hasCategoryContext && topic.isBlank()) return Page.empty(pageable);
        String keyword = firstText(req.getKeyword(), campaign.getProductService(),
            String.join(" ", niches), campaign.getName(), campaign.getBrief());
        if (!hasText(req.getKeyword()) && !productEvidenceQuery.isBlank()) keyword = productEvidenceQuery;
        Long min = maximum(CreatorDiscoveryContract.DEFINITION.minFollowers(), maximum(campaign.getFollowerMin(), req.getMinFollowers()));
        Long max = minimum(campaign.getFollowerMax(), req.getMaxFollowers());
        String queryVector = null;
        String queryText = String.join(" ",
            firstText(campaign.getProductService(), campaign.getName()),
            firstText(campaign.getBrief()),
            campaign.getNiches() == null ? "" : String.join(" ", campaign.getNiches()),
            firstText(req.getKeyword())).trim();
        if (hasText(req.getKeyword())) queryText = req.getKeyword().trim();
        req.setRelevanceQuery(DiscoveryRelevanceQuery.build(
            campaign.getProductService(), campaign.getBrief(),
            campaign.getNiches() == null ? "" : String.join(" ", campaign.getNiches()),
            req.getKeyword()));
        if (!queryText.isBlank()) {
            try {
                var vector = aiServiceClient.getEmbedding(queryText);
                if (validEmbedding(vector)) queryVector = vector.toString();
            } catch (Exception e) {
                log.warn("Discovery query embedding unavailable; retaining context filters and lexical retrieval: {}", e.getMessage());
            }
        }
        var locations = DiscoveryLocations.expand(campaign.getLocations());
        boolean hasLocations = !locations.isEmpty();
        // Restore progressive retrieval: preserve exact matches, then supplement a sparse
        // pool (<5) with increasingly relaxed campaign preferences. UI filters remain hard.
        int maxStage = req.getScope() == DiscoveryScope.CAMPAIGN_MATCHED ? 0 : 3;
        var selected = new LinkedHashMap<String, HybridDiscoveryCreatorProjection>();
        for (int stage = 0; stage <= maxStage && (stage == 0 || selected.size() < 5); stage++) {
            if (stage == 1 && !hasLocations) continue;
            if (stage == 2 && campaign.getFollowerMin() == null && campaign.getFollowerMax() == null) continue;
            boolean similar = stage == 3;
            var stageNiches = similar ? DiscoveryNiches.related(campaign.getNiches(), productNiches) : niches;
            Long stageMin = stage < 2 ? min : maximum(CreatorDiscoveryContract.DEFINITION.minFollowers(),
                maximum(similar ? null : widenedMin(campaign.getFollowerMin()), req.getMinFollowers()));
            Long stageMax = stage < 2 ? max : minimum(similar ? null : widenedMax(campaign.getFollowerMax()), req.getMaxFollowers());
            if (stageMin != null && stageMax != null && stageMin > stageMax) continue;
            var stageRequest = req.toBuilder().similarityExpansion(similar).build();
            var pool = metricRepository.searchDiscoveryCreators(
                hasPlatforms, hasPlatforms ? campaign.getPlatforms() : List.of("__NONE__"),
                !stageNiches.isEmpty(), stageNiches.isEmpty() ? List.of("__NONE__") : stageNiches, stageMin, stageMax,
                keyword, topic, queryVector, stageRequest,
                stage == 0 && hasLocations, stage == 0 && hasLocations ? locations : List.of("__NONE__"),
                hasText(req.getNiche()) ? DiscoveryNiches.expand(List.of(req.getNiche())) : List.of("__NONE__"),
                productNiches.isEmpty() ? List.of("__NONE__") : productNiches,
                PageRequest.of(0, 50));
            for (var row : pool.getContent()) {
                String key = row.getMasterId() != null ? "MASTER:" + row.getMasterId()
                    : "ACCOUNT:" + (row.getCreatorId() != null ? row.getCreatorId() : row.getId());
                if (selected.containsKey(key) || selected.size() >= 50) continue;
                var reasons = new ArrayList<String>();
                if (stage > 0 && hasLocations && (row.getLocation() == null
                    || !locations.contains(row.getLocation().trim().toLowerCase(Locale.ROOT)))) reasons.add("LOCATION");
                if (stage >= 2 && (row.getFollowers() == null
                    || (campaign.getFollowerMin() != null && row.getFollowers() < campaign.getFollowerMin())
                    || (campaign.getFollowerMax() != null && row.getFollowers() > campaign.getFollowerMax()))) reasons.add("FOLLOWERS");
                if (similar) reasons.add("TOPIC");
                selected.put(key, reasons.isEmpty() ? row : new ExpandedDiscoveryCreator(row, reasons));
            }
            log.info("Discovery campaign={} stage={} retrieved={} merged={} vectorAvailable={}",
                campaignId, stage, pool.getNumberOfElements(), selected.size(), queryVector != null);
        }
        var top = new ArrayList<>(selected.values());
        long offset = pageable.getOffset();
        var content = offset >= top.size() ? List.<HybridDiscoveryCreatorProjection>of()
            : top.subList((int) offset, Math.min((int) offset + size, top.size()));
        return new PageImpl<>(content, pageable, top.size());
    }

    private static Long widenedMin(Long value) { return value == null ? null : value - value / 5; }
    private static Long widenedMax(Long value) {
        return value == null ? null : value > Long.MAX_VALUE - value / 5 ? Long.MAX_VALUE : value + value / 5;
    }

    private static void validate(DiscoverySearchRequest req) {
        if ((req.getMinFollowers() != null && req.getMinFollowers() < 0)
            || (req.getMaxFollowers() != null && req.getMaxFollowers() < 0)
            || (req.getMinFollowers() != null && req.getMaxFollowers() != null
                && req.getMinFollowers() > req.getMaxFollowers()))
            throw new BadRequestException("Invalid follower range");
        if (hasText(req.getTier()) && !List.of("NANO", "MICRO", "MACRO", "MEGA")
            .contains(req.getTier().trim().toUpperCase(Locale.ROOT)))
            throw new BadRequestException("Unknown creator tier");
        if (req.getMinEr() != null && req.getMaxEr() != null
            && req.getMinEr().compareTo(req.getMaxEr()) > 0)
            throw new BadRequestException("Invalid engagement rate range");
        if (req.getMinFee() != null && req.getMaxFee() != null
            && req.getMinFee().compareTo(req.getMaxFee()) > 0)
            throw new BadRequestException("Invalid fee range");
    }

    public List<RelaxationSuggestion> getRelaxationSuggestions(UUID campaignId) {
        Permissions.require(Permission.SEARCH_CREATOR);
        Campaign campaign = campaignRepository.findById(campaignId)
            .orElseThrow(() -> new ResourceNotFoundException("Campaign", "id", campaignId));
        if (campaign.getBrandProfile() == null
                || campaign.getBrandProfile().getUser() == null
                || !campaign.getBrandProfile().getUser().getId().equals(Permissions.actor().getId())) {
            throw new ForbiddenException("Campaign belongs to another brand");
        }

        boolean hasPlatforms = campaign.getPlatforms() != null && !campaign.getPlatforms().isEmpty();
        var platforms = hasPlatforms
            ? campaign.getPlatforms().stream().filter(CreatorDiscoveryService::hasText)
                .map(s -> s.trim().toUpperCase(Locale.ROOT)).toList()
            : List.of("__NONE__");
        var niches = DiscoveryNiches.expand(campaign.getNiches());
        boolean hasNiches = !niches.isEmpty();
        Long minFollowers = maximum(CreatorDiscoveryContract.DEFINITION.minFollowers(), campaign.getFollowerMin());
        Long maxFollowers = campaign.getFollowerMax();
        var baseReq = DiscoverySearchRequest.builder().similarityExpansion(false).relevanceQuery("").build();

        long baselineCount = metricRepository.countDiscoveryCreators(
            hasPlatforms, platforms,
            hasNiches, hasNiches ? niches : List.of("__NONE__"),
            minFollowers, maxFollowers,
            "", "", null, baseReq,
            false, List.of("__NONE__"),
            List.of("__NONE__"), List.of("__NONE__"));

        List<RelaxationSuggestion> suggestions = new ArrayList<>();

        if (campaign.getFollowerMin() != null || campaign.getFollowerMax() != null) {
            Long relaxedMin = maximum(CreatorDiscoveryContract.DEFINITION.minFollowers(), widenedMin(campaign.getFollowerMin()));
            Long relaxedMax = campaign.getFollowerMax() == null ? null
                : (campaign.getFollowerMax() > Long.MAX_VALUE / 3 ? Long.MAX_VALUE : Math.round(campaign.getFollowerMax() * 2.5));
            long relaxedCount = metricRepository.countDiscoveryCreators(
                hasPlatforms, platforms,
                hasNiches, hasNiches ? niches : List.of("__NONE__"),
                relaxedMin, relaxedMax,
                "", "", null, baseReq,
                false, List.of("__NONE__"),
                List.of("__NONE__"), List.of("__NONE__"));
            long delta = Math.max(0L, relaxedCount - baselineCount);
            if (delta > 0) {
                suggestions.add(RelaxationSuggestion.builder()
                    .dimension("FOLLOWERS")
                    .title("Mở rộng khoảng follower")
                    .fromLabel(formatFollowerRange(campaign.getFollowerMin(), campaign.getFollowerMax()))
                    .toLabel(formatFollowerRange(relaxedMin, relaxedMax))
                    .additionalCount(delta)
                    .minFollowers(relaxedMin)
                    .maxFollowers(relaxedMax)
                    .build());
            }
        }

        if (hasNiches) {
            long relaxedCount = metricRepository.countDiscoveryCreators(
                hasPlatforms, platforms,
                false, List.of("__NONE__"),
                minFollowers, maxFollowers,
                "", "", null, baseReq,
                false, List.of("__NONE__"),
                List.of("__NONE__"), List.of("__NONE__"));
            long delta = Math.max(0L, relaxedCount - baselineCount);
            if (delta > 0) {
                String fromNiche = campaign.getNiches() != null && !campaign.getNiches().isEmpty()
                    ? String.join(", ", campaign.getNiches()) : "Ngành chiến dịch";
                suggestions.add(RelaxationSuggestion.builder()
                    .dimension("NICHE")
                    .title("Mở rộng ngành hàng")
                    .fromLabel(fromNiche)
                    .toLabel("Tất cả ngành liên quan")
                    .additionalCount(delta)
                    .minFollowers(minFollowers)
                    .maxFollowers(maxFollowers)
                    .build());
            }
        }

        if (hasPlatforms && platforms.size() < 3) {
            long relaxedCount = metricRepository.countDiscoveryCreators(
                false, List.of("__NONE__"),
                hasNiches, hasNiches ? niches : List.of("__NONE__"),
                minFollowers, maxFollowers,
                "", "", null, baseReq,
                false, List.of("__NONE__"),
                List.of("__NONE__"), List.of("__NONE__"));
            long delta = Math.max(0L, relaxedCount - baselineCount);
            if (delta > 0) {
                suggestions.add(RelaxationSuggestion.builder()
                    .dimension("PLATFORM")
                    .title("Mở rộng nền tảng")
                    .fromLabel(String.join(", ", platforms))
                    .toLabel("TikTok, Instagram & Facebook")
                    .additionalCount(delta)
                    .minFollowers(minFollowers)
                    .maxFollowers(maxFollowers)
                    .build());
            }
        }

        return suggestions;
    }

    private static String formatFollowerRange(Long min, Long max) {
        String minStr = min == null ? "0" : compactCount(min);
        String maxStr = max == null ? "∞" : compactCount(max);
        return minStr + " – " + maxStr;
    }

    private static String compactCount(long n) {
        if (n >= 1_000_000) return String.format(Locale.US, "%.1fM", n / 1_000_000.0).replace(".0M", "M");
        if (n >= 1_000) return Math.round(n / 1_000.0) + "K";
        return String.valueOf(n);
    }

    private Page<HybridDiscoveryCreatorProjection> discoverSystemWide(
            Campaign campaign, DiscoverySearchRequest req, Pageable pageable) {
        String keyword = firstText(req.getKeyword());
        List<String> uiNiches = hasText(req.getNiche())
            ? DiscoveryNiches.expand(List.of(req.getNiche()))
            : List.of("__NONE__");

        String relax = hasText(req.getRelaxDimension())
            ? req.getRelaxDimension().trim().toUpperCase(Locale.ROOT)
            : "";
        boolean isSingleRelaxation = List.of("FOLLOWERS", "NICHE", "PLATFORM").contains(relax);

        boolean keepCampaignPlatforms = isSingleRelaxation && !"PLATFORM".equals(relax)
            && campaign.getPlatforms() != null && !campaign.getPlatforms().isEmpty();
        List<String> campaignPlatforms = keepCampaignPlatforms
            ? campaign.getPlatforms().stream().filter(CreatorDiscoveryService::hasText)
                .map(s -> s.trim().toUpperCase(Locale.ROOT)).toList()
            : List.of("__NONE__");

        List<String> campaignNiches = (isSingleRelaxation && !"NICHE".equals(relax))
            ? DiscoveryNiches.expand(campaign.getNiches())
            : List.of();
        boolean keepCampaignNiches = !campaignNiches.isEmpty();

        Long minFollowers;
        Long maxFollowers;
        if (isSingleRelaxation && "FOLLOWERS".equals(relax)) {
            Long relaxedMin = maximum(CreatorDiscoveryContract.DEFINITION.minFollowers(), widenedMin(campaign.getFollowerMin()));
            Long relaxedMax = campaign.getFollowerMax() == null ? null
                : (campaign.getFollowerMax() > Long.MAX_VALUE / 3 ? Long.MAX_VALUE : Math.round(campaign.getFollowerMax() * 2.5));
            minFollowers = maximum(relaxedMin, req.getMinFollowers());
            maxFollowers = minimum(relaxedMax, req.getMaxFollowers());
        } else if (isSingleRelaxation) {
            Long campMin = maximum(CreatorDiscoveryContract.DEFINITION.minFollowers(), campaign.getFollowerMin());
            minFollowers = maximum(campMin, req.getMinFollowers());
            maxFollowers = minimum(campaign.getFollowerMax(), req.getMaxFollowers());
        } else {
            minFollowers = maximum(CreatorDiscoveryContract.DEFINITION.minFollowers(), req.getMinFollowers());
            maxFollowers = req.getMaxFollowers();
        }
        if (minFollowers != null && maxFollowers != null && minFollowers > maxFollowers) {
            return Page.empty(pageable);
        }

        String queryVector = null;
        if (hasText(keyword)) {
            try {
                var vector = aiServiceClient.getEmbedding(keyword);
                if (validEmbedding(vector)) queryVector = vector.toString();
            } catch (Exception e) {
                log.warn("System-wide discovery embedding unavailable; falling back to lexical search: {}", e.getMessage());
            }
        }

        String relevanceQuery = DiscoveryRelevanceQuery.build(
            campaign.getProductService(), campaign.getBrief(),
            campaign.getNiches() == null ? "" : String.join(" ", campaign.getNiches()),
            req.getKeyword());

        var systemRequest = req.toBuilder()
            .similarityExpansion(false)
            .relevanceQuery(relevanceQuery)
            .build();

        var slice = metricRepository.searchDiscoveryCreators(
            keepCampaignPlatforms, campaignPlatforms,
            keepCampaignNiches, keepCampaignNiches ? campaignNiches : List.of("__NONE__"),
            minFollowers, maxFollowers,
            keyword, "", queryVector, systemRequest,
            false, List.of("__NONE__"),
            uiNiches, List.of("__NONE__"),
            pageable);

        Set<UUID> excludedIds = loadExcludedCreatorIds(campaign.getId());
        var mapped = new ArrayList<HybridDiscoveryCreatorProjection>(slice.getNumberOfElements());
        for (var row : slice.getContent()) {
            var eligibility = evaluateCampaignEligibility(row, campaign, excludedIds);
            mapped.add(new ExpandedDiscoveryCreator(
                row,
                eligibility.reasons(),
                eligibility.status(),
                eligibility.reasons(),
                DiscoveryScope.SYSTEM_WIDE.name(),
                true
            ));
        }

        long counted = metricRepository.countDiscoveryCreators(
            false, List.of("__NONE__"),
            false, List.of("__NONE__"),
            minFollowers, maxFollowers,
            keyword, "", queryVector, systemRequest,
            false, List.of("__NONE__"),
            uiNiches, List.of("__NONE__"));
        long total = counted > 0
            ? counted
            : pageable.getOffset() + slice.getNumberOfElements() + (slice.hasNext() ? pageable.getPageSize() : 0L);
        return new PageImpl<>(mapped, pageable, total);
    }

    private Set<UUID> loadExcludedCreatorIds(UUID campaignId) {
        Set<UUID> excluded = new HashSet<>();
        if (campaignContextRepository == null) return excluded;
        try {
            List<CampaignContext> contexts = campaignContextRepository.findByCampaignIdOrderByContextVersionDesc(campaignId);
            if (!contexts.isEmpty()) {
                var data = contexts.get(0).getContextData();
                if (data != null && data.has("excludedCreatorIds") && data.get("excludedCreatorIds").isArray()) {
                    for (var node : data.get("excludedCreatorIds")) {
                        try {
                            excluded.add(UUID.fromString(node.asText()));
                        } catch (Exception ignored) { }
                    }
                }
            }
        } catch (Exception e) {
            log.warn("Unable to read excludedCreatorIds for campaign {}: {}", campaignId, e.getMessage());
        }
        return excluded;
    }

    private record EligibilityEvaluation(String status, List<String> reasons) { }

    private static EligibilityEvaluation evaluateCampaignEligibility(
            HybridDiscoveryCreatorProjection row, Campaign campaign, Set<UUID> excludedIds) {
        List<String> reasons = new ArrayList<>();
        boolean hardIneligible = false;
        boolean insufficientData = false;

        if (row.getCreatorId() != null && excludedIds.contains(row.getCreatorId())) {
            reasons.add("EXCLUDED_BY_FEEDBACK");
            hardIneligible = true;
        }

        String platform = row.getPlatform() != null ? row.getPlatform().trim().toUpperCase(Locale.ROOT) : "";
        if (platform.isEmpty()) {
            reasons.add("MISSING_PLATFORM");
            insufficientData = true;
        } else if (campaign.getPlatforms() != null && !campaign.getPlatforms().isEmpty()) {
            boolean matchesPlatform = campaign.getPlatforms().stream()
                .anyMatch(p -> p != null && p.trim().equalsIgnoreCase(platform));
            if (!matchesPlatform) {
                reasons.add("PLATFORM_MISMATCH");
                hardIneligible = true;
            }
        }

        Long followers = row.getFollowers();
        if (followers == null) {
            if (campaign.getFollowerMin() != null || campaign.getFollowerMax() != null) {
                reasons.add("MISSING_FOLLOWERS");
                insufficientData = true;
            }
        } else {
            if ((campaign.getFollowerMin() != null && followers < campaign.getFollowerMin())
                || (campaign.getFollowerMax() != null && followers > campaign.getFollowerMax())) {
                reasons.add("OUTSIDE_FOLLOWER_RANGE");
            }
        }

        if (hardIneligible) {
            return new EligibilityEvaluation("OUTSIDE_REQUIREMENTS", reasons);
        }
        if (!reasons.isEmpty()) {
            return new EligibilityEvaluation(insufficientData ? "INSUFFICIENT_DATA" : "OUTSIDE_REQUIREMENTS", reasons);
        }
        return new EligibilityEvaluation("MEETS_REQUIREMENTS", List.of());
    }

    private static Long maximum(Long a, Long b) {
        if (a == null) return b;
        if (b == null) return a;
        return Math.max(a, b);
    }
    private static boolean validEmbedding(List<Float> vector) {
        return vector != null && vector.size() == CreatorDiscoveryContract.DEFINITION.embeddingDimensions()
            && vector.stream().allMatch(v -> v != null && Float.isFinite(v))
            && vector.stream().anyMatch(v -> v != 0.0f);
    }
    private static Long minimum(Long a, Long b) {
        if (a == null) return b;
        if (b == null) return a;
        return Math.min(a, b);
    }
    private static boolean hasText(String value) { return value != null && !value.isBlank(); }
    private static String firstText(String... values) {
        for (var value : values) if (hasText(value)) return value.trim();
        return "";
    }
}
