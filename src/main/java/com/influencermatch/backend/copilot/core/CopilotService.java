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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@Slf4j
public class CopilotService {

  private static final Duration PROVIDER_TIMEOUT = Duration.ofSeconds(12);

  private final CopilotDomainRegistry registry;
  private final AiProviderGateway aiProviderGateway;
  private final CopilotPromptSanitizer sanitizer;
  private final CopilotResponseValidator validator;
  private final CopilotRateLimiter rateLimiter;
  private final Clock clock;

  public CopilotChatResponse chat(CopilotChatRequest request) {
    AuthenticatedActor actor = AuthenticatedActor.fromSecurityContext();
    rateLimiter.check(actor.userId());

    String locale = sanitizer.normalizeLocale(request.locale());
    String question = sanitizer.sanitizeQuestion(request.question());
    List<CopilotConversationTurn> boundedConversation =
        sanitizer.sanitizeConversation(request.conversation());

    CopilotDomain domain = CopilotDomain.fromWire(request.domain());
    var adapterOpt = registry.find(domain);
    if (domain == CopilotDomain.UNSUPPORTED
        || adapterOpt.isEmpty()
        || !adapterOpt.get().metadata().implemented()) {
      return unsupportedResponse(request.requestId(), domain, locale, actor);
    }

    CopilotDomainAdapter adapter = adapterOpt.get();
    AuthorizedCopilotContext context =
        adapter.resolveContext(actor, request.context(), request.workflow(), locale);

    CopilotIntent intent = adapter.resolveIntent(question);
    CopilotEvidence evidence = adapter.collectEvidence(context, intent);
    if (!evidence.available()) {
      return adapter.buildFallback(request.requestId(), evidence, question);
    }

    CopilotPromptContext promptContext =
        adapter.buildPromptContext(evidence, question, boundedConversation);
    CopilotProviderResult providerResult =
        aiProviderGateway.generate(promptContext, PROVIDER_TIMEOUT);

    CopilotResponseValidator.ValidationResult validation =
        validator.validate(providerResult, evidence.facts());

    if (!validation.valid()) {
      log.info(
          "Copilot using deterministic fallback domain={} reason={}",
          domain,
          validation.rejectionReason());
      return withSafeActions(adapter.buildFallback(request.requestId(), evidence, question));
    }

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
    return new CopilotChatResponse(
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
        fallback.asOf());
  }

  private CopilotChatResponse unsupportedResponse(
      String requestId, CopilotDomain domain, String locale, AuthenticatedActor actor) {
    boolean en = "en".equals(locale);
    String domainName = domain.name();
    String answer =
        en
            ? "Copilot is not yet implemented for this workflow domain (" + domainName + ")."
            : "Copilot chưa được triển khai cho phân hệ này (" + domainName + ").";
    String limitation =
        en
            ? "This shared Copilot core routes to registered domain adapters only."
            : "Lõi Copilot dùng chung chỉ định tuyến tới các domain adapter đã được triển khai.";
    return new CopilotChatResponse(
        requestId,
        domainName + ":UNSUPPORTED:" + actor.userId(),
        domainName,
        CopilotMode.UNSUPPORTED,
        CopilotStatus.UNSUPPORTED,
        answer,
        List.of(CopilotSectionDto.warning(en ? "Unsupported context" : "Ngữ cảnh chưa hỗ trợ", List.of(limitation))),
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
