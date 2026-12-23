package com.influencermatch.backend.creator.service;

import com.influencermatch.backend.audit.service.AuditService;
import com.influencermatch.backend.common.dto.PageResponse;
import com.influencermatch.backend.creator.dto.DataQualityDtos.*;
import com.influencermatch.backend.creator.model.PublicCreatorMetric;
import com.influencermatch.backend.creator.repository.*;
import com.influencermatch.backend.exception.*;
import com.influencermatch.backend.security.permission.*;
import jakarta.persistence.EntityManager;
import jakarta.validation.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@PreAuthorize("hasAuthority('REVIEW_CREATOR_CLASSIFICATION')")
public class DataQualityService {
  private static final Pattern CONTACT_IN_BIO = Pattern.compile(
      "(?i)(booking|contact|zalo|liên hệ|work|hợp tác|[\\w.-]+@[\\w.-]+\\.\\w+|0\\d{9,10})");
  private final DataQualityRepository metrics;
  private final CreatorRepository creators;
  private final EntityManager em;
  private final AuditService audit;
  private final Validator validator;
  private final com.influencermatch.backend.taxonomy.repository.NicheRepository niches;
  private final com.influencermatch.backend.audit.repository.AuditLogRepository auditLogs;

  private boolean needsReview(PublicCreatorMetric metric) {
    String niche = metric.getNiche();
    return niche == null || niche.isBlank() || "UNKNOWN".equalsIgnoreCase(niche.trim())
        || (metric.getDataConfidence() != null
            && metric.getDataConfidence().compareTo(BigDecimal.valueOf(
                com.influencermatch.backend.discovery.service.CreatorDiscoveryContract.DEFINITION.minDataConfidence())) < 0);
  }

  @Transactional(readOnly = true)
  public PageResponse<QualityItem> pending(int page, int size) {
    Permissions.require(Permission.REVIEW_CREATOR_CLASSIFICATION);
    return PageResponse.from(metrics.pending(PageRequest.of(Math.max(0, page), Math.min(100, Math.max(1, size))))
        .map(this::item));
  }

  @Transactional(readOnly = true)
  public java.util.List<QualityItem> reviewStatuses(java.util.List<String> names) {
    Permissions.require(Permission.REVIEW_CREATOR_CLASSIFICATION);
    var normalized = names.stream().map(name -> name.trim().replaceFirst("^@+", "").toLowerCase(java.util.Locale.ROOT)).distinct().toList();
    if (normalized.isEmpty()) return java.util.List.of();
    var latest = new java.util.LinkedHashMap<UUID, QualityItem>();
    for (var metric : metrics.reviewedByUserNames(normalized)) latest.putIfAbsent(metric.getCreator().getId(), item(metric));
    return java.util.List.copyOf(latest.values());
  }

  @Transactional
  public QualityItem approve(UUID id, ApproveRequest request) {
    Permissions.require(Permission.REVIEW_CREATOR_CLASSIFICATION);
    var violations = validator.validate(request);
    if (!violations.isEmpty()) throw new ConstraintViolationException(violations);
    UUID creatorId = metrics.creatorId(id).orElseThrow(() -> new NotFoundException("Metric not found"));
    // Same lock order as ingestion: creator first, then its metric snapshot.
    creators.findLockedById(creatorId).orElseThrow(() -> new NotFoundException("Creator not found"));
    PublicCreatorMetric metric = metrics.findLocked(id).orElseThrow(() -> new NotFoundException("Metric not found"));
    em.refresh(metric);
    var latest = metrics.findFirstByCreatorIdOrderByCollectedAtDescIdDesc(creatorId);
    if (latest.isEmpty() || !latest.get().getId().equals(id) || !("KOC".equals(metric.getCreatorType()) || "KOL".equals(metric.getCreatorType()))
        || !needsReview(metric)
        || metric.getQualityReviewedAt() != null) {
      throw new ConflictException(ErrorCode.DATA_QUALITY_REVIEW_CONFLICT, "Snapshot is no longer pending review");
    }
    QualityItem before = item(metric);
    boolean reclassified = request.creatorType() != null && !request.creatorType().equals(metric.getCreatorType());
    if (reclassified && (request.reason() == null || request.reason().isBlank())) {
      throw new BadRequestException("Cần ghi rõ lý do khi sửa phân loại KOL/KOC");
    }
    String approvedNiche = request.niche() == null ? metric.getNiche() : request.niche();
    if (approvedNiche == null || approvedNiche.isBlank() || "UNKNOWN".equalsIgnoreCase(approvedNiche.trim())) {
      throw new BadRequestException("Cần xác định ngành hàng cụ thể trước khi duyệt");
    }
    List<String> rawParts = Arrays.stream(approvedNiche.split(","))
        .map(String::trim)
        .filter(s -> !s.isBlank())
        .distinct()
        .toList();
    if (rawParts.isEmpty()) {
      throw new BadRequestException("Cần xác định ngành hàng cụ thể trước khi duyệt");
    }
    List<String> canonicalNames = new ArrayList<>();
    for (String part : rawParts) {
      var approved = niches.findByNameIgnoreCaseAndActiveTrue(part)
          .orElseThrow(() -> new BadRequestException("Ngành hàng '" + part + "' không thuộc danh mục đang bật. Vui lòng chọn lại."));
      if (!canonicalNames.contains(approved.getName())) {
        canonicalNames.add(approved.getName());
      }
    }
    String joinedNiches = String.join(", ", canonicalNames);
    if (request.creatorType() != null) metric.setCreatorType(request.creatorType());
    metric.setNiche(joinedNiches);
    if (!canonicalNames.isEmpty()) {
      metric.setCategory(com.influencermatch.backend.discovery.service.CreatorDiscoveryContract
          .classify(canonicalNames.get(0), joinedNiches).category());
    }
    metric.setQualityReviewedBy(Permissions.actor());
    metric.setQualityReviewedAt(LocalDateTime.now());
    metrics.flush();
    QualityItem after = item(metric);
    audit.record("APPROVE_DATA_QUALITY", "PublicCreatorMetric", id, before, after,
        request.reason() != null && !request.reason().isBlank() ? request.reason()
            : "Phê duyệt thẩm định thủ công phân loại " + metric.getCreatorType());
    return after;
  }

  @Transactional
  public QualityItem reject(UUID id, RejectRequest request) {
    Permissions.require(Permission.REVIEW_CREATOR_CLASSIFICATION);
    if (request == null) request = new RejectRequest(null, null);
    var violations = validator.validate(request);
    if (!violations.isEmpty()) throw new ConstraintViolationException(violations);
    UUID creatorId = metrics.creatorId(id).orElseThrow(() -> new NotFoundException("Metric not found"));
    creators.findLockedById(creatorId).orElseThrow(() -> new NotFoundException("Creator not found"));
    PublicCreatorMetric metric = metrics.findLocked(id).orElseThrow(() -> new NotFoundException("Metric not found"));
    em.refresh(metric);
    var latest = metrics.findFirstByCreatorIdOrderByCollectedAtDescIdDesc(creatorId);
    if (latest.isEmpty() || !latest.get().getId().equals(id) || !("KOC".equals(metric.getCreatorType()) || "KOL".equals(metric.getCreatorType()))
        || !needsReview(metric)
        || metric.getQualityReviewedAt() != null) {
      throw new ConflictException(ErrorCode.DATA_QUALITY_REVIEW_CONFLICT, "Snapshot is no longer pending review");
    }
    QualityItem before = item(metric);
    String newType = (request != null && request.reclassifiedType() != null && !request.reclassifiedType().isBlank())
        ? request.reclassifiedType()
        : "REJECTED";
    metric.setCreatorType(newType);
    metric.setQualityReviewedBy(Permissions.actor());
    metric.setQualityReviewedAt(LocalDateTime.now());
    metrics.flush();
    QualityItem after = item(metric);
    String reason = (request != null && request.reason() != null && !request.reason().isBlank())
        ? request.reason()
        : "Human rejected KOC classification";
    audit.record("REJECT_DATA_QUALITY", "PublicCreatorMetric", id, before, after, reason);
    return after;
  }

  private QualityItem item(PublicCreatorMetric metric) {
    var c = metric.getCreator();
    return new QualityItem(metric.getId(), c.getId(), c.getPlatform(), c.getUserName(), c.getDisplayName(),
        c.getProfileUrl(), metric.getNiche(), metric.getContentSummary(), metric.getDataConfidence(),
        metric.getCollectedAt(), metric.getQualityReviewedBy() == null ? null : metric.getQualityReviewedBy().getId(),
        metric.getQualityReviewedAt(), metric.getCreatorType(), null, completeness(metric));
  }

  private DataCompleteness completeness(PublicCreatorMetric metric) {
    var creator = metric.getCreator();
    var fields = new ArrayList<CompletenessField>();
    addCompletenessField(fields, "avatar", "Ảnh đại diện",
        (creator.getAvatarUrl() != null && !creator.getAvatarUrl().isBlank())
            || (creator.getAvatarStorageKey() != null && !creator.getAvatarStorageKey().isBlank()),
        "Đã lưu ảnh đại diện", "Chưa có ảnh đại diện");
    addCompletenessField(fields, "bio", "Tiểu sử kênh", hasText(metric.getBio()),
        "Đã có tiểu sử", "Chưa có tiểu sử");
    addCompletenessField(fields, "followers", "Người theo dõi", metric.getFollowers() != null && metric.getFollowers() > 0,
        metric.getFollowers() == null ? "" : metric.getFollowers().toString(), "Chưa có số người theo dõi");
    addCompletenessField(fields, "views", "Lượt xem trung bình", metric.getAvgViews() != null && metric.getAvgViews().signum() > 0,
        metric.getAvgViews() == null ? "" : metric.getAvgViews().toPlainString(), "Chưa có lượt xem");
    addCompletenessField(fields, "likes", "Lượt thích trung bình", metric.getAvgLikes() != null && metric.getAvgLikes().signum() > 0,
        metric.getAvgLikes() == null ? "" : metric.getAvgLikes().toPlainString(), "Chưa có lượt thích");
    boolean classified = hasUsableLabel(metric.getCategory(), "UNKNOWN", "GENERAL", "KHÁC")
        && hasUsableLabel(metric.getNiche(), "UNKNOWN", "GENERAL", "KHÁC");
    addCompletenessField(fields, "classification", "Ngành hàng", classified,
        hasText(metric.getNiche()) ? metric.getNiche() : "", "Chưa phân loại ngành hàng");
    boolean hasContact = hasText(metric.getContact())
        || (metric.getBio() != null && CONTACT_IN_BIO.matcher(metric.getBio()).find());
    addCompletenessField(fields, "contact", "Liên hệ công việc", hasContact,
        hasText(metric.getContact()) ? "Đã có thông tin liên hệ" : "Tìm thấy trong tiểu sử",
        "Chưa có thông tin liên hệ");
    int present = (int) fields.stream().filter(CompletenessField::present).count();
    return new DataCompleteness(present, fields.size(), Math.round(present * 100f / fields.size()), List.copyOf(fields));
  }

  private static void addCompletenessField(List<CompletenessField> fields, String key, String label,
      boolean present, String presentDetail, String missingDetail) {
    fields.add(new CompletenessField(key, label, present, present ? presentDetail : missingDetail));
  }

  private static boolean hasText(String value) {
    return value != null && !value.isBlank();
  }

  private static boolean hasUsableLabel(String value, String... invalidValues) {
    if (!hasText(value)) return false;
    String normalized = value.trim();
    return java.util.Arrays.stream(invalidValues).noneMatch(invalid -> invalid.equalsIgnoreCase(normalized));
  }

  @Transactional(readOnly = true)
  public List<QualityItem> auditReviewStatuses(List<UUID> creatorIds) {
    Permissions.require(Permission.REVIEW_CREATOR_CLASSIFICATION);
    if (creatorIds.isEmpty() || creatorIds.size() > 200) throw new BadRequestException("Chọn từ 1 đến 200 hồ sơ");
    // Preload creators in one batch so metric.getCreator() hits the persistence context instead of lazy-loading in chunks.
    creators.findAllById(creatorIds);
    var latest = metrics.latestForCreators(creatorIds);
    var visible = new java.util.HashSet<>(metrics.discoverableCreatorIds(creatorIds));
    var decisions = new java.util.HashMap<UUID, AuditDecision>();
    if (!latest.isEmpty()) for (var log : auditLogs.qualityDecisions(latest.stream().map(PublicCreatorMetric::getId).toList())) {
      var old = log.getOldValue();
      var after = log.getNewValue();
      if (old == null) continue;
      var profile = old.has("profile") ? old.path("profile") : old;
      decisions.putIfAbsent(log.getEntityId(), new AuditDecision(log.getAction(), log.getDescription(), log.getUserId(), log.getCreatedAt(),
          profile.path("creatorType").asText(), profile.path("niche").asText(),
          old.path("discoveryEligible").isBoolean() ? old.path("discoveryEligible").asBoolean() : null,
          after != null && after.path("discoveryEligible").isBoolean() ? after.path("discoveryEligible").asBoolean() : null));
    }
    return latest.stream().map(metric -> withImpact(metric, visible.contains(metric.getCreator().getId()), decisions.get(metric.getId()))).toList();
  }

  @Transactional
  public QualityItem reviewAuditedCreator(UUID creatorId, AuditReviewRequest request) {
    Permissions.require(Permission.REVIEW_CREATOR_CLASSIFICATION);
    var violations = validator.validate(request);
    if (!violations.isEmpty()) throw new ConstraintViolationException(violations);
    boolean keep = "KEEP".equals(request.action());
    if (keep != List.of("KOC", "KOL").contains(request.creatorType()))
      throw new BadRequestException("Loại hồ sơ không phù hợp với quyết định");
    creators.findLockedById(creatorId).orElseThrow(() -> new NotFoundException("Creator not found"));
    PublicCreatorMetric metric = metrics.findFirstByCreatorIdOrderByCollectedAtDescIdDesc(creatorId)
        .orElseThrow(() -> new NotFoundException("Metric not found"));
    metric = metrics.findLocked(metric.getId()).orElseThrow(() -> new NotFoundException("Metric not found"));
    em.refresh(metric);
    if (!metric.getId().equals(request.expectedMetricId()) || !request.expectedCollectedAt().equals(metric.getCollectedAt())
        || !java.util.Objects.equals(metric.getQualityReviewedAt(), request.expectedQualityReviewedAt()))
      throw new ConflictException(ErrorCode.DATA_QUALITY_REVIEW_CONFLICT,
          "Hồ sơ đã có dữ liệu mới hoặc đã được duyệt. Vui lòng tải lại trạng thái.");
    QualityItem before = item(metric);
    boolean beforeEligible = metrics.discoverableCreatorIds(List.of(creatorId)).contains(creatorId);
    String approvedNiche = null;
    String approvedCategory = null;
    if (keep) {
      if (request.niche() == null || request.niche().isBlank()) throw new BadRequestException("Chọn ngành hàng trước khi giữ hồ sơ");
      List<String> names = new ArrayList<>();
      for (String part : request.niche().split(",")) {
        var niche = niches.findByNameIgnoreCaseAndActiveTrue(part.trim())
            .orElseThrow(() -> new BadRequestException("Ngành hàng không thuộc danh mục đang bật"));
        if (!names.contains(niche.getName())) names.add(niche.getName());
      }
      approvedNiche = String.join(", ", names);
      approvedCategory = com.influencermatch.backend.discovery.service.CreatorDiscoveryContract
          .classify(names.get(0), approvedNiche).category();
    }
    metric.setCreatorType(request.creatorType());
    if (keep) { metric.setNiche(approvedNiche); metric.setCategory(approvedCategory); }
    metric.setQualityReviewedBy(Permissions.actor());
    metric.setQualityReviewedAt(LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS));
    metrics.flush();
    QualityItem after = item(metric);
    boolean afterEligible = metrics.discoverableCreatorIds(List.of(creatorId)).contains(creatorId);
    audit.record(keep ? "KEEP_AUDITED_CREATOR" : "EXCLUDE_AUDITED_CREATOR", "PublicCreatorMetric",
        metric.getId(), new AuditReviewSnapshot(before, beforeEligible), new AuditReviewSnapshot(after, afterEligible), request.reason().trim());
    return withImpact(metric, afterEligible, new AuditDecision(keep ? "KEEP_AUDITED_CREATOR" : "EXCLUDE_AUDITED_CREATOR",
        request.reason().trim(), Permissions.actor().getId(), metric.getQualityReviewedAt(), before.creatorType(), before.niche(), beforeEligible, afterEligible));
  }

  private QualityItem withImpact(PublicCreatorMetric metric, boolean eligible, AuditDecision decision) {
    QualityItem value = item(metric);
    String reason = eligible ? "Đủ điều kiện trong nguồn tìm kiếm nhà sáng tạo"
        : metric.getCreator().isDiscoveryHidden() ? "Hồ sơ đang được ẩn khỏi tìm kiếm"
        : !List.of("KOC", "KOL").contains(metric.getCreatorType() == null ? "" : metric.getCreatorType()) ? "Đã loại khỏi nhóm nhà sáng tạo"
        : metric.getFreshnessStatus() == null || !List.of("FRESH", "STALE").contains(metric.getFreshnessStatus().name()) ? "Dữ liệu đã cũ, cần thu thập bổ sung"
        : "Chưa đủ độ tin cậy hoặc chưa xác định ngành hàng";
    return new QualityItem(value.metricId(), value.creatorId(), value.platform(), value.userName(), value.displayName(), value.profileUrl(),
        value.niche(), value.contentSummary(), value.dataConfidence(), value.collectedAt(), value.qualityReviewedBy(), value.qualityReviewedAt(),
        value.creatorType(), new AuditImpact(eligible, reason, decision), value.dataCompleteness());
  }
}
