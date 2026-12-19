package com.influencermatch.backend.creator.service;

import com.influencermatch.backend.creator.client.CrawlerServiceClient;
import com.influencermatch.backend.creator.dto.CreatorCollectionRequestResponse;
import com.influencermatch.backend.creator.repository.CreatorRepository;
import com.influencermatch.backend.exception.BusinessException;
import com.influencermatch.backend.exception.ErrorCode;
import com.influencermatch.backend.relationship.dto.AddShortlistItemRequest;
import com.influencermatch.backend.relationship.enums.ShortlistSource;
import com.influencermatch.backend.relationship.service.ShortlistService;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class CreatorCollectionRequestService {
  private static final Pattern USERNAME = Pattern.compile("[\\p{L}\\p{N}._-]{2,100}");
  private final CreatorCollectionRequestStore store;
  private final CreatorRepository creators;
  private final CrawlerServiceClient crawler;
  private final ShortlistService shortlist;

  private record Target(String platform, String username) {}

  public CreatorCollectionRequestResponse request(UUID campaignId, UUID requestId, String platformInput,
      String profileInput) {
    Target target = normalize(platformInput, profileInput);
    var request = store.reserve(campaignId, requestId, target.platform(), target.username());
    if (!request.created()) {
      var resolved = request.status().equals("FOUND") ? addToCampaign(request) : request;
      return response(resolved, message(resolved.status()));
    }

    try {
      Map<String, Object> result = crawler.retryCrawl(target.username(), target.platform())
          .orElseThrow(() -> new IllegalStateException("Crawler did not accept request"));
      Object task = result.get("task_id");
      if (!"success".equalsIgnoreCase(String.valueOf(result.get("status"))) || task == null) {
        store.dispatched(request, false, null);
        throw unavailable();
      }
      store.dispatched(request, true, String.valueOf(task));
      var queued = new CreatorCollectionRequestStore.Request(request.id(), request.campaignId(), null,
          request.platform(), request.username(), String.valueOf(task),
          "QUEUED", request.requestedAt(), false, false);
      return response(queued, message("QUEUED"));
    } catch (Exception failure) {
      store.dispatched(request, false, null);
      throw unavailable();
    }
  }

  public List<CreatorCollectionRequestResponse> list(UUID campaignId) {
    return store.list(campaignId).stream().map(this::refreshStatus).map(request ->
        response(request, message(request.status()))).toList();
  }

  private CreatorCollectionRequestStore.Request refreshStatus(CreatorCollectionRequestStore.Request request) {
    if (request.status().equals("FAILED") || (request.status().equals("FOUND") && request.shortlistAdded())) return request;
    var existing = creators.findDiscoverableByPlatformAndUsername(request.platform(), request.username());
    if (!existing.isEmpty()) {
      var creatorId = existing.getFirst().getId();
      store.updateStatus(request.id(), "FOUND", creatorId);
      return addToCampaign(withStatus(request, "FOUND", creatorId));
    }
    var detail = crawler.getCreatorDetail(request.username(), request.platform());
    if (detail.isEmpty()) return request;
    Object rawStatus = detail.get().get("staging_status");
    if (!(rawStatus instanceof Map<?, ?> staging)) return request;
    String processing = String.valueOf(staging.get("status"));
    String next = switch (processing.toUpperCase(Locale.ROOT)) {
      case "DEEP_CRAWL_QUEUED", "DEEP_CRAWLING", "PREFLIGHT_RUNNING" -> "COLLECTING";
      case "FAILED", "INGESTED", "PREFLIGHT_DONE" -> "FAILED";
      default -> request.status();
    };
    if (!next.equals(request.status())) store.updateStatus(request.id(), next, null);
    return withStatus(request, next, request.creatorId());
  }

  private static CreatorCollectionRequestStore.Request withStatus(
      CreatorCollectionRequestStore.Request request, String status, UUID creatorId) {
    return new CreatorCollectionRequestStore.Request(request.id(), request.campaignId(), creatorId,
        request.platform(), request.username(), request.taskId(), status,
        request.requestedAt(), request.created(), request.shortlistAdded());
  }

  private CreatorCollectionRequestStore.Request addToCampaign(CreatorCollectionRequestStore.Request request) {
    if (request.creatorId() == null || request.shortlistAdded()) return request;
    try {
      shortlist.addCreatorToShortlist(request.campaignId(), AddShortlistItemRequest.builder()
          .creatorId(request.creatorId())
          .source(ShortlistSource.MANUAL_DISCOVERY)
          .note("Creator được brand yêu cầu thu thập ngoài hệ thống")
          .build());
      store.markAddedToShortlist(request.id());
      return new CreatorCollectionRequestStore.Request(request.id(), request.campaignId(), request.creatorId(),
          request.platform(), request.username(), request.taskId(), request.status(), request.requestedAt(),
          request.created(), true);
    } catch (RuntimeException failure) {
      return request;
    }
  }

  private CreatorCollectionRequestResponse response(
      CreatorCollectionRequestStore.Request request, String message) {
    return new CreatorCollectionRequestResponse(request.id(), request.campaignId(), request.creatorId(),
        request.platform(), request.username(), request.status(), request.taskId(), request.shortlistAdded(),
        CreatorCollectionRequestStore.CAMPAIGN_LIMIT, store.countForCampaign(request.campaignId()),
        request.requestedAt(), message);
  }

  private static String message(String status) {
    return switch (status) {
      case "FOUND" -> "Creator đã được thêm vào danh sách của chiến dịch.";
      case "COLLECTING" -> "Đang thu thập. Nếu kênh đủ điều kiện, creator sẽ tự được thêm vào chiến dịch khi hoàn tất.";
      case "FAILED", "DISPATCH_FAILED" -> "Chưa thu thập được creator; lượt này không tính vào giới hạn chiến dịch. Bạn có thể thử lại.";
      default -> "Đã nhận yêu cầu. Creator sẽ được thêm vào chiến dịch sau khi thu thập và kiểm tra thành công.";
    };
  }

  private static BusinessException unavailable() {
    return new BusinessException(ErrorCode.CRAWLER_UNAVAILABLE,
        "Dịch vụ thu thập chưa nhận yêu cầu. Lượt thu thập đã được hoàn lại.");
  }

  private static Target normalize(String platformInput, String profileInput) {
    String platform = platformInput == null ? "" : platformInput.trim().toUpperCase(Locale.ROOT);
    if (!List.of("TIKTOK", "INSTAGRAM", "FACEBOOK").contains(platform))
      throw new com.influencermatch.backend.exception.ValidationException("Chỉ hỗ trợ TikTok, Instagram và Facebook.");
    String value = profileInput == null ? "" : profileInput.trim();
    if (value.isEmpty()) throw new com.influencermatch.backend.exception.ValidationException("Nhập username hoặc đường dẫn kênh.");
    if (value.matches("(?i)^(www\\.|m\\.)?(tiktok\\.com|instagram\\.com|facebook\\.com|fb\\.com)/.*"))
      value = "https://" + value;
    String username = value;
    if (value.contains("://")) {
      try {
        URI uri = URI.create(value);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        boolean supportedHost = switch (platform) {
          case "TIKTOK" -> host.equals("tiktok.com") || host.endsWith(".tiktok.com");
          case "INSTAGRAM" -> host.equals("instagram.com") || host.endsWith(".instagram.com");
          case "FACEBOOK" -> host.equals("facebook.com") || host.endsWith(".facebook.com")
              || host.equals("fb.com") || host.endsWith(".fb.com");
          default -> false;
        };
        if (!supportedHost) throw new IllegalArgumentException();
        if (platform.equals("FACEBOOK") && uri.getPath() != null && uri.getPath().toLowerCase(Locale.ROOT).endsWith("profile.php")) {
          username = java.util.Arrays.stream(uri.getQuery().split("&"))
              .filter(part -> part.startsWith("id=")).map(part -> part.substring(3)).findFirst().orElse("");
        } else {
          username = uri.getPath() == null ? "" : uri.getPath().replaceAll("^/+|/+$", "").split("/")[0];
          if (platform.equals("TIKTOK")) username = username.replaceFirst("^@", "");
        }
      } catch (RuntimeException invalidUrl) {
        throw new com.influencermatch.backend.exception.ValidationException("Đường dẫn không khớp nền tảng đã chọn. Hãy kiểm tra lại link kênh.");
      }
    }
    username = username.trim().replaceFirst("^@+", "");
    if (!USERNAME.matcher(username).matches())
      throw new com.influencermatch.backend.exception.ValidationException("Không đọc được username từ link. Hãy nhập username công khai của kênh.");
    return new Target(platform, username);
  }
}
