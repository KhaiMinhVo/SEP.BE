package com.influencermatch.backend.copilot.core;

import com.influencermatch.backend.copilot.context.AuthenticatedActor;
import com.influencermatch.backend.copilot.context.AuthorizedCopilotContext;
import com.influencermatch.backend.copilot.context.CopilotIntent;
import com.influencermatch.backend.copilot.dto.CopilotActionDto;
import com.influencermatch.backend.copilot.dto.CopilotChatRequest;
import com.influencermatch.backend.copilot.dto.CopilotChatResponse;
import com.influencermatch.backend.copilot.dto.CopilotConversationTurn;
import com.influencermatch.backend.copilot.dto.CopilotSectionDto;
import com.influencermatch.backend.copilot.provider.AiProviderGateway;
import com.influencermatch.backend.copilot.provider.CopilotPromptContext;
import com.influencermatch.backend.copilot.provider.CopilotProviderResult;
import com.influencermatch.backend.copilot.registry.CopilotDomainAdapter;
import com.influencermatch.backend.copilot.registry.CopilotDomainRegistry;
import com.influencermatch.backend.copilot.registry.CopilotEvidence;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
@Slf4j
public class CopilotService {

  private static final Duration PROVIDER_TIMEOUT = Duration.ofSeconds(12);

  private final CopilotDomainRegistry registry;
  private final AiProviderGateway aiProviderGateway;
  private final CopilotPromptSanitizer sanitizer;
  private final CopilotResponseValidator validator;
  private final CopilotRateLimiter rateLimiter;
  private final Clock clock;
  private final CopilotAssistantProperties assistantProperties;
  private final CopilotConfidentialityGuard confidentialityGuard;
  private final CopilotUsageTracker usageTracker;

  @Autowired
  public CopilotService(
      CopilotDomainRegistry registry,
      AiProviderGateway aiProviderGateway,
      CopilotPromptSanitizer sanitizer,
      CopilotResponseValidator validator,
      CopilotRateLimiter rateLimiter,
      Clock clock,
      CopilotAssistantProperties assistantProperties,
      CopilotConfidentialityGuard confidentialityGuard,
      CopilotUsageTracker usageTracker) {
    this.registry = registry;
    this.aiProviderGateway = aiProviderGateway;
    this.sanitizer = sanitizer;
    this.validator = validator;
    this.rateLimiter = rateLimiter;
    this.clock = clock;
    this.assistantProperties = assistantProperties;
    this.confidentialityGuard = confidentialityGuard;
    this.usageTracker = usageTracker;
  }

  public CopilotService(
      CopilotDomainRegistry registry,
      AiProviderGateway aiProviderGateway,
      CopilotPromptSanitizer sanitizer,
      CopilotResponseValidator validator,
      CopilotRateLimiter rateLimiter,
      Clock clock) {
    this(
        registry,
        aiProviderGateway,
        sanitizer,
        validator,
        rateLimiter,
        clock,
        new CopilotAssistantProperties(),
        new CopilotConfidentialityGuard(),
        new CopilotUsageTracker(new CopilotAssistantProperties(), clock));
  }

  private static boolean containsOtp(String text) {
    if (text == null) return false;
    String value = text.trim().replaceAll("(?<=\\d)[ -](?=\\d)", "");
    return value.matches("[0-9]{6}") || value.matches("(?is).*(otp|mã xác thực|verification code).*")
        && value.matches("(?s).*[0-9]{6}.*");
  }

  public CopilotChatResponse chat(CopilotChatRequest request) {
    AuthenticatedActor actor = AuthenticatedActor.fromSecurityContext();
    rateLimiter.check(actor.userId());

    String locale = sanitizer.normalizeLocale(request.locale());
    if ("COMMERCIAL".equalsIgnoreCase(request.domain()) &&
        (containsOtp(request.question()) || request.conversation()!=null && request.conversation().stream()
          .anyMatch(turn -> turn!=null && "user".equalsIgnoreCase(turn.role()) && containsOtp(turn.content()))))
      throw new com.influencermatch.backend.exception.ValidationException("Enter verification codes only in the contract dialog.");
    String question = sanitizer.sanitizeQuestion(request.question());
    List<CopilotConversationTurn> boundedConversation =
        sanitizer.sanitizeConversation(request.conversation());
    int maxTurns = Math.max(2, assistantProperties.getMaxConversationExchanges() * 2);
    if (boundedConversation.size() > maxTurns) {
      boundedConversation = boundedConversation.subList(boundedConversation.size() - maxTurns, boundedConversation.size());
    }

    CopilotDomain domain = CopilotDomain.fromWire(request.domain());
    var adapterOpt = registry.find(domain);
    if (domain == CopilotDomain.UNSUPPORTED
        || adapterOpt.isEmpty()
        || !adapterOpt.get().metadata().implemented()) {
      return unsupportedResponse(request.requestId(), domain, locale, actor);
    }

    if (confidentialityGuard.isRestrictedTechnicalQuestion(question)) {
      usageTracker.recordDeterministic();
      return restrictedTechnicalResponse(request.requestId(), domain, locale, actor);
    }

    CopilotDomainAdapter adapter = adapterOpt.get();
    AuthorizedCopilotContext context =
        adapter.resolveContext(actor, request.context(), request.workflow(), locale);

    question = adapter.contextualize(question, boundedConversation);
    CopilotIntent intent = adapter.resolveIntent(question);
    if (CopilotIntent.GENERAL_INQUIRY.equals(intent) && isClearlyOffTopic(question)) {
      return unsupportedResponse(request.requestId(), domain, locale, actor);
    }
    var local = adapter.localAnswer(request.requestId(), context, intent, question);
    if (local.isPresent()) {
      usageTracker.recordDeterministic();
      return withSafeActions(local.get());
    }
    CopilotEvidence evidence = adapter.collectEvidence(context, intent);
    if (!evidence.available()) {
      usageTracker.recordFallback();
      return withSafeActions(adapter.buildFallback(request.requestId(), evidence, question));
    }

    if (adapter.canAnswerDeterministically(evidence, question)) {
      usageTracker.recordDeterministic();
      return withSafeActions(adapter.buildFallback(request.requestId(), evidence, question));
    }

    String cacheKey =
        context.contextKey()
            + "|"
            + locale
            + "|"
            + intent.name()
            + "|"
            + question.toLowerCase(java.util.Locale.ROOT)
            + "|"
            + evidence.facts().hashCode();
    var cached = usageTracker.getCached(cacheKey);
    if (cached.isPresent()) {
      CopilotChatResponse hit = cached.get();
      return new CopilotChatResponse(
          request.requestId(),
          hit.contextKey(),
          hit.domain(),
          hit.mode(),
          hit.status(),
          hit.answer(),
          hit.sections(),
          hit.facts(),
          hit.limitations(),
          hit.suggestedQuestions(),
          hit.actions(),
          hit.asOf(), hit.detailDisplay());
    }

    CopilotPromptContext promptContext =
        confidentialityGuard.filterPromptContext(
            adapter.buildPromptContext(evidence, question, boundedConversation));

    var acquire = usageTracker.tryAcquireAiSlot(actor.userId(), promptContext);
    if (acquire != CopilotUsageTracker.AcquireResult.ALLOWED) {
      usageTracker.recordFallback();
      log.info("Match Assistant quota/budget fallback domain={} reason={}", domain, acquire);
      return withSafeActions(adapter.buildFallback(request.requestId(), evidence, question));
    }

    CopilotProviderResult providerResult;
    try {
      Duration timeout = Duration.ofSeconds(Math.max(1, assistantProperties.getProviderTimeoutSeconds()));
      providerResult = aiProviderGateway.generate(promptContext, timeout);
    } finally {
      usageTracker.releaseAiSlot(actor.userId());
    }

    if (providerResult != null
        && providerResult.answer() != null
        && "OUT_OF_SCOPE".equalsIgnoreCase(providerResult.answer().trim())) {
      return unsupportedResponse(request.requestId(), domain, locale, actor);
    }

    CopilotResponseValidator.ValidationResult validation =
        validator.validate(providerResult, evidence.facts());

    if (!validation.valid() || !confidentialityGuard.isResponseSafe(providerResult)) {
      usageTracker.recordFallback();
      log.info(
          "Copilot using deterministic fallback domain={} reason={}",
          domain,
          validation.valid() ? "CONFIDENTIALITY_GUARD" : validation.rejectionReason());
      return withSafeActions(adapter.buildFallback(request.requestId(), evidence, question));
    }

    usageTracker.recordProviderCall(
        usageTracker.estimatePromptTokens(promptContext),
        usageTracker.estimateTokens(validation.answer()));

    List<String> mergedLimitations = mergeUnique(evidence.limitations(), validation.limitations());
    List<String> suggestedQuestions =
        validation.suggestedQuestions().isEmpty()
            ? defaultQuestions(adapter, locale)
            : validation.suggestedQuestions();

    List<CopilotSectionDto> sections = new ArrayList<>(validation.sections());
    if (sections.stream().noneMatch(s -> "FACTS".equals(s.type())) && !evidence.facts().isEmpty()) {
      sections.add(
          CopilotSectionDto.facts(
              "en".equals(locale) ? "Verified facts" : "Dữ liệu xác thực",
              evidence.facts().stream().map(f -> f.id()).toList()));
    }

    List<CopilotActionDto> safeActions = validator.filterSafeActions(evidence.allowedActions());
    CopilotChatResponse aiResponse =
        new CopilotChatResponse(
            request.requestId(),
            context.contextKey(),
            domain.name(),
            CopilotMode.AI,
            CopilotStatus.SUCCESS,
            validation.answer(),
            List.copyOf(sections),
            evidence.facts(),
            mergedLimitations,
            suggestedQuestions,
            safeActions,
            evidence.asOf());
    aiResponse = withSafeActions(adapter.verifyAnswer(aiResponse, evidence));
    if (aiResponse.mode() != CopilotMode.AI) {
      usageTracker.recordFallback();
      return aiResponse;
    }
    usageTracker.putCache(cacheKey, aiResponse);
    return aiResponse;
  }

  private CopilotChatResponse restrictedTechnicalResponse(
      String requestId, CopilotDomain domain, String locale, AuthenticatedActor actor) {
    boolean en = "en".equals(locale);
    String summary = confidentialityGuard.publicFourMemorySummary(locale);
    return new CopilotChatResponse(
        requestId,
        domain.name() + ":PUBLIC_POLICY:" + actor.userId(),
        domain.name(),
        CopilotMode.DETERMINISTIC,
        CopilotStatus.SUCCESS,
        summary,
        List.of(
            CopilotSectionDto.text(
                en ? "Business-level explanation" : "Giải thích ở mức nghiệp vụ",
                summary)),
        List.of(),
        List.of(
            en
                ? "Internal scoring formulas, weights, thresholds, and prompts are not disclosed."
                : "Công thức, trọng số, ngưỡng nội bộ và system prompt không được công khai.") ,
        List.of(),
        List.of(),
        Instant.now(clock).toString());
  }

  private CopilotChatResponse withSafeActions(CopilotChatResponse fallback) {
    return new CopilotChatResponse(
        fallback.requestId(),
        fallback.contextKey(),
        fallback.domain(),
        fallback.mode(),
        fallback.status(),
        fallback.answer(),
        fallback.sections(),
        fallback.facts(),
        fallback.limitations(),
        fallback.suggestedQuestions(),
        validator.filterSafeActions(fallback.actions()),
        fallback.asOf(), fallback.detailDisplay());
  }

  private static boolean isClearlyOffTopic(String question) {
    if (question == null || question.isBlank()) return true;
    String lower = question.toLowerCase(java.util.Locale.ROOT);
    return lower.matches(
        ".*(số điện thoại|phone number|thời tiết|weather|giá vàng|bóng đá|xổ số|ăn cơm|tán gẫu|kể chuyện|làm thơ).*");
  }

  private CopilotChatResponse unsupportedResponse(
      String requestId, CopilotDomain domain, String locale, AuthenticatedActor actor) {
    boolean en = "en".equals(locale);
    String domainName = domain.name();
    String answer =
        en
            ? "This page does not have specific campaign data yet. Please open a campaign so I can help with details!"
            : "Trang này chưa có dữ liệu chiến dịch cụ thể. Bạn hãy mở một chiến dịch để mình hỗ trợ chi tiết nhé!";
    String limitation =
        en
            ? "You can switch to a campaign page or open the Support tab if you need help."
            : "Bạn có thể mở một chiến dịch hoặc chuyển sang mục Hỗ trợ nếu cần giúp đỡ thêm.";
    return new CopilotChatResponse(
        requestId,
        domainName + ":UNSUPPORTED:" + actor.userId(),
        domainName,
        CopilotMode.UNSUPPORTED,
        CopilotStatus.UNSUPPORTED,
        answer,
        List.of(),
        List.of(),
        List.of(limitation),
        List.of(),
        List.of(),
        Instant.now(clock).toString());
  }

  private static List<String> defaultQuestions(CopilotDomainAdapter adapter, String locale) {
    var meta = adapter.metadata();
    return "en".equals(locale) ? meta.suggestedQuestionsEn() : meta.suggestedQuestionsVi();
  }

  private static List<String> mergeUnique(List<String> first, List<String> second) {
    Set<String> merged = new LinkedHashSet<>();
    if (first != null) merged.addAll(first);
    if (second != null) merged.addAll(second);
    return List.copyOf(merged);
  }
}
