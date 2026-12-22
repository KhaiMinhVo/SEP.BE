package com.influencermatch.backend.campaign.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencermatch.backend.brand.enums.Platform;
import com.influencermatch.backend.campaign.dto.CampaignAutofillRequest;
import com.influencermatch.backend.campaign.dto.CampaignAutofillResponse;
import com.influencermatch.backend.campaign.enums.CampaignObjective;
import com.influencermatch.backend.config.GeminiProperties;
import com.influencermatch.backend.admin.service.AiUsageService;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;

@Service
@RequiredArgsConstructor
@Slf4j
public class GeminiCampaignAutofillService {

  private final GeminiProperties geminiProperties;
  private final ObjectMapper objectMapper;
  private final HttpClient httpClient =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private final ConcurrentHashMap<String, CachedAutofill> cache = new ConcurrentHashMap<>();

  private record CachedAutofill(CampaignAutofillResponse response, Instant expiresAt) {}

  private static final Pattern BUDGET_MILLION_RE =
      Pattern.compile("(\\d+(?:[.,]\\d+)?)\\s*(?:triệu|trieu|tr|m)\\b", Pattern.CASE_INSENSITIVE);
  private static final Pattern BUDGET_VND_RE =
      Pattern.compile("(\\d{1,3}(?:[.,]\\d{3})+)\\s*(?:đ|vnd|vnđ)?\\b", Pattern.CASE_INSENSITIVE);
  private static final Pattern CREATOR_COUNT_RE =
      Pattern.compile("(\\d+)\\s*(?:nhà sáng tạo|creator|kol|koc|bạn|người|kênh)\\b", Pattern.CASE_INSENSITIVE);
  private static final Pattern DURATION_WEEKS_RE =
      Pattern.compile("(\\d+)\\s*(?:tuần|tuan|weeks?)\\b", Pattern.CASE_INSENSITIVE);
  private static final Pattern DURATION_DAYS_RE =
      Pattern.compile("(\\d+)\\s*(?:ngày|ngay|days?)\\b", Pattern.CASE_INSENSITIVE);

  private record ExtractedTruth(
      BigDecimal totalBudget,
      List<Platform> platforms,
      CampaignObjective objective,
      Integer targetCreatorCount,
      com.influencermatch.backend.campaign.enums.CreatorMode creatorMode,
      Integer durationDays,
      List<String> niches) {}
  @Autowired(required = false)
  private AiUsageService aiUsageService;

  // ───────────────────────────────────────────────────────────────────────────
  //  Public API
  // ───────────────────────────────────────────────────────────────────────────

  /**
   * Given a short natural-language brand prompt, calls Gemini (with Truth Mode pre/post-validation,
   * TTL caching, and deterministic rule-based fallback if Gemini is unavailable).
   */
  public CampaignAutofillResponse autofill(CampaignAutofillRequest request) {
    boolean isEn = request.lang() != null && request.lang().toLowerCase(Locale.ROOT).startsWith("en");
    String normalizedPrompt = request.prompt().trim();
    String cacheKey = (isEn ? "en:" : "vi:") + normalizedPrompt.toLowerCase(Locale.ROOT);

    CachedAutofill cached = cache.get(cacheKey);
    if (cached != null && cached.expiresAt().isAfter(Instant.now())) {
      return cached.response();
    }

    ExtractedTruth truth = extractTruth(normalizedPrompt);
    CampaignAutofillResponse result;
    try {
      String prompt = buildPrompt(normalizedPrompt, isEn);
      String rawJson = callGemini(prompt);
      CampaignAutofillResponse parsed = parseResponse(rawJson);
      result = applyTruthMode(parsed, truth);
    } catch (Exception ex) {
      log.warn("Gemini autofill unavailable ({}), using rule-based fallback", ex.getMessage());
      result = buildRuleFallback(normalizedPrompt, truth, isEn);
    }

    if (cache.size() > 200) {
      cache.clear();
    }
    cache.put(cacheKey, new CachedAutofill(result, Instant.now().plus(Duration.ofMinutes(15))));
    return result;
  }

  // ───────────────────────────────────────────────────────────────────────────
  //  Prompt Engineering
  // ───────────────────────────────────────────────────────────────────────────

  private String buildPrompt(String userInput, boolean isEn) {
    LocalDate today = LocalDate.now();
    LocalDate defaultStart = today.plusDays(7);
    LocalDate defaultEnd = today.plusDays(37);
    String outputLang = isEn ? "English" : "Vietnamese";

    return """
        You are an expert marketing campaign assistant for an influencer marketing platform.
        A brand user has provided a prompt describing their campaign.

        === CORE DIRECTIVES (STRICT COMPLIANCE REQUIRED) ===
        1. STRICT FAITHFUL EXTRACTION (HIGHEST PRIORITY):
           If the brand description contains specific details for ANY field (such as exact product/service, campaign name, objective, platforms, budget amount, target audience, timeline/dates, follower count, or content format), you MUST STRICTLY FOLLOW AND USE the user's exact values. DO NOT override, alter, adjust, or hallucinate different values.
           Add the names of all fields that were explicitly extracted from the user's prompt into the "extractedFields" array.

        2. INTELLIGENT INFERENCE (ONLY FOR FIELDS OMITTED / MISSING IN USER PROMPT):
           If the user prompt lacks or does not specify certain parameters, you MUST INFER professional, realistic, and contextually appropriate recommendations for this campaign based on the product/industry.
           Add the names of all fields that were inferred/suggested by AI into the "inferredFields" array.

        3. PROVENANCE INTEGRITY:
           - "extractedFields" and "inferredFields" MUST be mutually exclusive and together categorize all populated parameters.
           - Recognized field names: ["name", "productService", "objective", "targetAudiences", "contentType", "startDate", "endDate", "platforms", "niches", "locations", "followerMin", "followerMax", "budgetMin", "budgetMax", "brief", "totalBudget"].

=== PLATFORM ENUM VALUES (use exactly these strings) ===
INSTAGRAM, TIKTOK, YOUTUBE, FACEBOOK, TWITTER, THREADS

=== OBJECTIVE ENUM VALUES (use exactly these strings) ===
AWARENESS, ENGAGEMENT, TRAFFIC, CONVERSION

        === OUTPUT FORMAT (return ONLY this JSON, nothing else) ===
        {
          "name": "string – concise campaign name (max 200 chars)",
          "productService": "string – what product/service is being promoted (max 500 chars)",
          "objective": "AWARENESS | ENGAGEMENT | TRAFFIC | CONVERSION",
          "targetAudiences": ["array of audience segments, e.g. 'Gen Z 18-24', 'Skincare enthusiasts'"],
          "contentType": "string – e.g. 'Short video review', 'Unboxing', 'Tutorial post'",
          "startDate": "YYYY-MM-DD (use user-specified date if given; otherwise default to %s)",
          "endDate": "YYYY-MM-DD (use user-specified date if given; otherwise default to %s)",
          "platforms": ["array of platform enum values: TIKTOK, INSTAGRAM, FACEBOOK"],
          "niches": ["relevant niches, e.g. 'beauty', 'skincare', 'lifestyle'"],
          "locations": ["target locations, e.g. 'Vietnam', 'Ho Chi Minh City'"],
          "followerMin": number | null (minimum follower count, e.g. 10000),
          "followerMax": number | null (maximum follower count, e.g. 500000),
          "budgetMin": number | null (minimum budget in VND, e.g. 5000000),
          "budgetMax": number | null (maximum budget in VND, e.g. 20000000),
          "brief": "Detailed editable campaign brief",
          "creatorMode": "SINGLE or MULTI or null when unspecified",
          "targetCreatorCount": null,
          "deliverables": [{"platform":"TIKTOK","contentType":"Review video","quantity":1}],
          "totalBudget": null,
          "currency":"VND",
          "creatorFeeMin":null,
          "creatorFeeMax":null,
          "extractedFields": ["array of field names provided directly by the user"],
          "inferredFields": ["array of field names inferred by AI because user omitted them"],
          "aiExplanation": "string in %s – concise explanation clearly stating which parameters were extracted directly from the user and why missing parameters were inferred as suggested"
        }

        === INFERENCE & BUDGET GUIDELINES ===
        - Budget:
          * If user mentions specific budget (e.g. 'ngân sách 20 triệu'), use that exact amount and classify under extractedFields.
          * 'budget tầm tầm' / 'trung bình' -> budgetMin: 10000000, budgetMax: 30000000 (inferred)
          * 'budget thấp' / 'tiết kiệm' -> budgetMin: 2000000, budgetMax: 10000000 (inferred)
          * 'budget lớn' / 'cao' -> budgetMin: 50000000, budgetMax: 200000000 (inferred)
          * Separate totalBudget for the entire campaign from creatorFeeMin/creatorFeeMax per Creator.
          * Only VND is supported.
        - Follower count (MUST use one of these 4 exact standard tiers):
          * 'nano' (Nano influencer) -> followerMin: 10000, followerMax: 50000
          * 'micro' (Micro influencer) -> followerMin: 50000, followerMax: 200000
          * 'macro' (Macro influencer / KOL lớn) -> followerMin: 100000, followerMax: 1000000
          * 'mega' (Mega influencer) -> followerMin: 500000, followerMax: null
          * If omitted -> pick the most suitable of the 4 exact tiers above aligned with budget and product tier (inferredFields).
        - Platforms:
          * If user names platforms, use ONLY user platforms (extractedFields).
          * If omitted -> infer most suitable platforms for the product (e.g. beauty/fashion -> TIKTOK, INSTAGRAM) (inferredFields).

        === BRAND USER PROMPT ===
        %s

        Remember: Return ONLY the JSON object, no markdown code block fences if possible, strictly valid JSON.
        """.formatted(defaultStart, defaultEnd, outputLang, userInput);
  }

  // ───────────────────────────────────────────────────────────────────────────
  //  Gemini HTTP Call
  // ───────────────────────────────────────────────────────────────────────────

  private String callGemini(String prompt) {
    if (geminiProperties.getApiKey() == null || geminiProperties.getApiKey().isBlank()) {
      throw new com.influencermatch.backend.exception.BusinessException(
          com.influencermatch.backend.exception.ErrorCode.AI_SERVICE_UNAVAILABLE,
          "Gemini API key is not configured. Please set GEMINI_API_KEY environment variable.");
    }

    String url =
        "%s/%s:generateContent?key=%s"
            .formatted(
                geminiProperties.getBaseUrl(),
                geminiProperties.getModel(),
                geminiProperties.getApiKey());

    String requestBody;
    try {
      requestBody =
          objectMapper.writeValueAsString(
              new java.util.LinkedHashMap<String, Object>() {
                {
                  put(
                      "contents",
                      List.of(
                          new java.util.LinkedHashMap<String, Object>() {
                            {
                              put(
                                  "parts",
                                  List.of(
                                      new java.util.LinkedHashMap<String, Object>() {
                                        {
                                          put("text", prompt);
                                        }
                                      }));
                            }
                          }));
                  put(
                      "generationConfig",
                      new java.util.LinkedHashMap<String, Object>() {
                        {
                          put(
                              "maxOutputTokens",
                              Math.max(geminiProperties.getMaxOutputTokens(), 2048));
                          put("temperature", geminiProperties.getTemperature());
                          put("responseMimeType", "application/json");
                        }
                      });
                }
              });
    } catch (Exception e) {
      throw new RuntimeException("Failed to serialize Gemini request", e);
    }

    HttpRequest httpRequest;
    try {
      httpRequest =
          HttpRequest.newBuilder()
              .uri(URI.create(url))
              .timeout(Duration.ofSeconds(20))
              .header("Content-Type", "application/json")
              .POST(HttpRequest.BodyPublishers.ofString(requestBody))
              .build();
    } catch (Exception e) {
      throw new RuntimeException("Failed to build Gemini HTTP request", e);
    }

    HttpResponse<String> response;
    try {
      response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
    } catch (Exception e) {
      log.error("Gemini API call failed", e);
      throw new com.influencermatch.backend.exception.BusinessException(
          com.influencermatch.backend.exception.ErrorCode.AI_SERVICE_UNAVAILABLE,
          "Failed to reach Gemini API: " + e.getMessage());
    }

    if (response.statusCode() != 200) {
      log.error("Gemini API error: status={}, body={}", response.statusCode(), response.body());
      throw new com.influencermatch.backend.exception.BusinessException(
          com.influencermatch.backend.exception.ErrorCode.AI_SERVICE_UNAVAILABLE,
          "Gemini API returned HTTP " + response.statusCode());
    }

    // Extract the text content from Gemini response
    try {
      JsonNode root = objectMapper.readTree(response.body());
      if (aiUsageService != null) aiUsageService.record(geminiProperties.getModel(), "CAMPAIGN_AUTOFILL", root);
      return root.path("candidates")
          .path(0)
          .path("content")
          .path("parts")
          .path(0)
          .path("text")
          .asText();
    } catch (Exception e) {
      throw new RuntimeException("Failed to parse Gemini API response structure", e);
    }
  }

  // ───────────────────────────────────────────────────────────────────────────
  //  Response Parsing
  // ───────────────────────────────────────────────────────────────────────────

  CampaignAutofillResponse parseResponse(String rawJson) {
    // Strip markdown code fences if Gemini ignored the responseMimeType hint
    String cleaned = rawJson.trim();
    if (cleaned.startsWith("```")) {
      cleaned = cleaned.replaceAll("^```[a-zA-Z]*\\n?", "").replaceAll("```$", "").trim();
    }

    JsonNode node;
    try {
      node = objectMapper.readTree(cleaned);
    } catch (Exception e) {
      log.error("Failed to parse Gemini JSON response: {}", cleaned);
      throw new com.influencermatch.backend.exception.BusinessException(
          com.influencermatch.backend.exception.ErrorCode.AI_PARSE_ERROR,
          "AI returned an invalid JSON response. Please try again.");
    }

    List<String> extracted = strings(node, "extractedFields");
    List<String> inferred = strings(node, "inferredFields");

    // Dynamic fallback if AI omitted provenance lists
    if (extracted.isEmpty() && inferred.isEmpty()) {
      inferred = List.of("targetAudiences", "niches", "locations", "followerMin", "followerMax", "budgetMin", "budgetMax", "contentType", "startDate", "endDate");
      extracted = List.of("productService");
    }

    Long[] normalizedFollowers = normalizeFollowerRange(longVal(node, "followerMin"), longVal(node, "followerMax"));

    return new CampaignAutofillResponse(
        text(node, "name"),
        text(node, "productService"),
        objective(node),
        strings(node, "targetAudiences"),
        text(node, "contentType"),
        date(node, "startDate"),
        date(node, "endDate"),
        platforms(node),
        strings(node, "niches"),
        strings(node, "locations"),
        normalizedFollowers[0],
        normalizedFollowers[1],
        decimal(node, "budgetMin"),
        decimal(node, "budgetMax"),
        extracted,
        inferred,
        text(node, "brief"),
        mode(node),
        node.path("targetCreatorCount").canConvertToInt()
            ? node.path("targetCreatorCount").intValue()
            : null,
        deliverables(node),
        decimal(node, "totalBudget"),
        "VND",
        decimal(node, "creatorFeeMin"),
        decimal(node, "creatorFeeMax"),
        text(node, "aiExplanation"));
  }

  // ───────────────────────────────────────────────────────────────────────────
  //  JSON helpers
  // ───────────────────────────────────────────────────────────────────────────

  private Long[] normalizeFollowerRange(Long min, Long max) {
    if (min == null && max == null) {
      return new Long[] {null, null};
    }
    if (min != null) {
      if (min >= 500_000L) return new Long[] {500_000L, null};
      if (min >= 100_000L) return new Long[] {100_000L, 1_000_000L};
      if (min >= 50_000L) return new Long[] {50_000L, 200_000L};
      return new Long[] {10_000L, 50_000L};
    }
    if (max > 1_000_000L) return new Long[] {500_000L, null};
    if (max > 200_000L) return new Long[] {100_000L, 1_000_000L};
    if (max > 50_000L) return new Long[] {50_000L, 200_000L};
    return new Long[] {10_000L, 50_000L};
  }

  private com.influencermatch.backend.campaign.enums.CreatorMode mode(JsonNode n) {
    try {
      return com.influencermatch.backend.campaign.enums.CreatorMode.valueOf(
          n.path("creatorMode").asText());
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  private List<com.influencermatch.backend.campaign.dto.CampaignDeliverable> deliverables(
      JsonNode n) {
    var out = new ArrayList<com.influencermatch.backend.campaign.dto.CampaignDeliverable>();
    if (n.path("deliverables").isArray())
      for (var d : n.path("deliverables")) {
        try {
          var platform = Platform.valueOf(d.path("platform").asText());
          var type = d.path("contentType").asText();
          int q = d.path("quantity").asInt();
          if (!type.isBlank() && q > 0)
            out.add(
                new com.influencermatch.backend.campaign.dto.CampaignDeliverable(
                    platform, type, q));
        } catch (IllegalArgumentException ignored) {
        }
      }
    return out;
  }

  private String text(JsonNode node, String field) {
    JsonNode v = node.get(field);
    return (v == null || v.isNull()) ? null : v.asText();
  }

  private Long longVal(JsonNode node, String field) {
    JsonNode v = node.get(field);
    return (v == null || v.isNull()) ? null : v.asLong();
  }

  private BigDecimal decimal(JsonNode node, String field) {
    JsonNode v = node.get(field);
    return (v == null || v.isNull()) ? null : v.decimalValue();
  }

  private LocalDate date(JsonNode node, String field) {
    JsonNode v = node.get(field);
    if (v == null || v.isNull()) return null;
    try {
      return LocalDate.parse(v.asText());
    } catch (DateTimeParseException e) {
      log.warn("Could not parse date field '{}': {}", field, v.asText());
      return null;
    }
  }

  private CampaignObjective objective(JsonNode node) {
    JsonNode v = node.get("objective");
    if (v == null || v.isNull()) return CampaignObjective.AWARENESS;
    try {
      return CampaignObjective.valueOf(v.asText().toUpperCase());
    } catch (IllegalArgumentException e) {
      log.warn("Unknown objective '{}', defaulting to AWARENESS", v.asText());
      return CampaignObjective.AWARENESS;
    }
  }

  private List<String> strings(JsonNode node, String field) {
    JsonNode arr = node.get(field);
    if (arr == null || !arr.isArray()) return List.of();
    List<String> result = new ArrayList<>();
    for (JsonNode item : arr) {
      if (!item.isNull()) result.add(item.asText().trim());
    }
    return result;
  }

  private List<Platform> platforms(JsonNode node) {
    JsonNode arr = node.get("platforms");
    if (arr == null || !arr.isArray()) return List.of();
    List<Platform> result = new ArrayList<>();
    for (JsonNode item : arr) {
      try {
        result.add(Platform.valueOf(item.asText().toUpperCase()));
      } catch (IllegalArgumentException e) {
        log.warn("Unknown platform '{}', skipping", item.asText());
      }
    }
    return result.isEmpty() ? List.of(Platform.INSTAGRAM, Platform.TIKTOK) : result;
  }

  // ───────────────────────────────────────────────────────────────────────────
  //  Truth Mode Pre-extraction, Post-validation & Rule-based Fallback
  // ───────────────────────────────────────────────────────────────────────────

  private ExtractedTruth extractTruth(String text) {
    String lower = text.toLowerCase(Locale.ROOT);

    BigDecimal budget = null;
    Matcher mMillion = BUDGET_MILLION_RE.matcher(text);
    if (mMillion.find()) {
      try {
        double millions = Double.parseDouble(mMillion.group(1).replace(',', '.'));
        budget = BigDecimal.valueOf(Math.round(millions * 1_000_000d));
      } catch (NumberFormatException ignored) {
      }
    } else {
      Matcher mVnd = BUDGET_VND_RE.matcher(text);
      if (mVnd.find()) {
        try {
          long val = Long.parseLong(mVnd.group(1).replace(".", "").replace(",", ""));
          if (val >= 500_000L) budget = BigDecimal.valueOf(val);
        } catch (NumberFormatException ignored) {
        }
      }
    }

    List<Platform> platforms = new ArrayList<>();
    if (lower.contains("tiktok")) platforms.add(Platform.TIKTOK);
    if (lower.contains("instagram") || lower.contains("ig")) platforms.add(Platform.INSTAGRAM);
    if (lower.contains("facebook") || lower.contains("fb")) platforms.add(Platform.FACEBOOK);

    CampaignObjective objective = null;
    if (lower.contains("doanh số") || lower.contains("bán hàng") || lower.contains("chuyển đổi")
        || lower.contains("sales") || lower.contains("conversion")) {
      objective = CampaignObjective.CONVERSION;
    } else if (lower.contains("tương tác") || lower.contains("engagement")) {
      objective = CampaignObjective.ENGAGEMENT;
    } else if (lower.contains("truy cập") || lower.contains("traffic")) {
      objective = CampaignObjective.TRAFFIC;
    } else if (lower.contains("nhận diện") || lower.contains("awareness")) {
      objective = CampaignObjective.AWARENESS;
    }

    Integer creatorCount = null;
    com.influencermatch.backend.campaign.enums.CreatorMode creatorMode = null;
    Matcher mCreators = CREATOR_COUNT_RE.matcher(text);
    if (mCreators.find()) {
      try {
        int count = Integer.parseInt(mCreators.group(1));
        if (count >= 1 && count <= 500) {
          creatorCount = count;
          creatorMode = count > 1
              ? com.influencermatch.backend.campaign.enums.CreatorMode.MULTI
              : com.influencermatch.backend.campaign.enums.CreatorMode.SINGLE;
        }
      } catch (NumberFormatException ignored) {
      }
    }

    Integer durationDays = null;
    Matcher mWeeks = DURATION_WEEKS_RE.matcher(text);
    if (mWeeks.find()) {
      try {
        int weeks = Integer.parseInt(mWeeks.group(1));
        if (weeks >= 1 && weeks <= 52) durationDays = weeks * 7;
      } catch (NumberFormatException ignored) {
      }
    } else {
      Matcher mDays = DURATION_DAYS_RE.matcher(text);
      if (mDays.find()) {
        try {
          int days = Integer.parseInt(mDays.group(1));
          if (days >= 1 && days <= 365) durationDays = days;
        } catch (NumberFormatException ignored) {
        }
      }
    }

    List<String> niches = new ArrayList<>();
    if (lower.contains("chống nắng") || lower.contains("skincare") || lower.contains("da") || lower.contains("mỹ phẩm") || lower.contains("beauty") || lower.contains("son")) {
      niches.add("beauty");
      niches.add("skincare");
    }
    if (lower.contains("thời trang") || lower.contains("fashion")) niches.add("fashion");
    if (lower.contains("ẩm thực") || lower.contains("đồ ăn") || lower.contains("food")) niches.add("food");
    if (lower.contains("công nghệ") || lower.contains("tech")) niches.add("technology");
    if (lower.contains("sinh viên") || lower.contains("lifestyle")) niches.add("lifestyle");

    return new ExtractedTruth(budget, platforms, objective, creatorCount, creatorMode, durationDays, niches);
  }

  private CampaignAutofillResponse applyTruthMode(CampaignAutofillResponse res, ExtractedTruth truth) {
    Set<String> extracted = new LinkedHashSet<>(res.extractedFields() != null ? res.extractedFields() : List.of());
    Set<String> inferred = new LinkedHashSet<>(res.inferredFields() != null ? res.inferredFields() : List.of());

    BigDecimal totalBudget = res.totalBudget();
    if (truth.totalBudget() != null) {
      totalBudget = truth.totalBudget();
      extracted.add("totalBudget");
      inferred.remove("totalBudget");
    }

    List<Platform> platforms = res.platforms();
    if (!truth.platforms().isEmpty()) {
      platforms = truth.platforms();
      extracted.add("platforms");
      inferred.remove("platforms");
    }

    CampaignObjective objective = res.objective();
    if (truth.objective() != null) {
      objective = truth.objective();
      extracted.add("objective");
      inferred.remove("objective");
    }

    Integer creatorCount = truth.targetCreatorCount() != null ? truth.targetCreatorCount() : res.targetCreatorCount();
    var creatorMode = truth.creatorMode() != null ? truth.creatorMode() : res.creatorMode();

    return new CampaignAutofillResponse(
        res.name(),
        res.productService(),
        objective,
        res.targetAudiences(),
        res.contentType(),
        res.startDate(),
        res.endDate(),
        platforms,
        res.niches(),
        res.locations(),
        res.followerMin(),
        res.followerMax(),
        res.budgetMin(),
        res.budgetMax(),
        List.copyOf(extracted),
        List.copyOf(inferred),
        res.brief(),
        creatorMode,
        creatorCount,
        res.deliverables(),
        totalBudget,
        res.currency(),
        res.creatorFeeMin(),
        res.creatorFeeMax(),
        res.aiExplanation());
  }

  private CampaignAutofillResponse buildRuleFallback(String prompt, ExtractedTruth truth, boolean isEn) {
    LocalDate start = LocalDate.now().plusDays(7);
    int days = truth.durationDays() != null ? truth.durationDays() : 28;
    LocalDate end = start.plusDays(days);
    List<Platform> platforms = truth.platforms().isEmpty() ? List.of(Platform.TIKTOK, Platform.INSTAGRAM) : truth.platforms();
    CampaignObjective objective = truth.objective() != null ? truth.objective() : CampaignObjective.AWARENESS;
    BigDecimal totalBudget = truth.totalBudget() != null ? truth.totalBudget() : BigDecimal.valueOf(15_000_000L);
    int count = truth.targetCreatorCount() != null ? truth.targetCreatorCount() : 3;
    var mode = truth.creatorMode() != null
        ? truth.creatorMode()
        : (count > 1
            ? com.influencermatch.backend.campaign.enums.CreatorMode.MULTI
            : com.influencermatch.backend.campaign.enums.CreatorMode.SINGLE);
    List<String> niches = truth.niches().isEmpty() ? List.of("lifestyle") : truth.niches();

    String shortName = prompt.length() > 60 ? prompt.substring(0, 57) + "..." : prompt;
    String explanation = isEn
        ? "Pre-filled directly from your description using smart rule extraction (AI service temporarily unavailable)."
        : "Đã tự động điền từ mô tả của bạn bằng bộ phân tích thông minh (AI tạm thời bận).";

    var deliverables = List.of(
        new com.influencermatch.backend.campaign.dto.CampaignDeliverable(
            platforms.get(0),
            isEn ? "Review video" : "Video đánh giá",
            Math.max(1, count)));

    return new CampaignAutofillResponse(
        shortName,
        shortName,
        objective,
        List.of(isEn ? "18-24" : "18-24"),
        isEn ? "Short review video" : "Video đánh giá ngắn",
        start,
        end,
        platforms,
        niches,
        List.of("Vietnam"),
        10_000L,
        50_000L,
        totalBudget,
        totalBudget,
        List.of("productService", "platforms", "objective", "totalBudget"),
        List.of("startDate", "endDate", "followerMin", "followerMax", "deliverables"),
        prompt,
        mode,
        count,
        deliverables,
        totalBudget,
        "VND",
        null,
        null,
        explanation);
  }
}
