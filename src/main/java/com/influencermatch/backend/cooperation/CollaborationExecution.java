package com.influencermatch.backend.cooperation;

import static com.influencermatch.backend.cooperation.DealStore.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.influencermatch.backend.audit.service.AuditService;
import com.influencermatch.backend.exception.*;
import com.influencermatch.backend.security.permission.*;
import com.influencermatch.backend.user.enums.Role;
import java.net.URI;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CollaborationExecution {
  final DealStore s;
  final DealService deals;
  final ExecutionSnapshot snapshots;
  final AuditService audit;
  final ExecutionHistoryReader history;
  final CollaborationVideo videos;
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  com.influencermatch.backend.notification.service.NotificationService notificationService;
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  com.influencermatch.backend.notification.service.RealtimeNotificationService realtimeNotificationService;

  UUID actor() {
    return Permissions.actor().getId();
  }

  boolean isBrand(Map<String, Object> c) {
    return Permissions.actor().getRole() == Role.BRAND && actor().equals(c.get("brand_user_id"));
  }

  private void requireRecorder(Map<String, Object> c, boolean external) {
    if (external ? !isBrand(c) : Permissions.actor().getRole() != Role.CREATOR)
      throw new ForbiddenException("Use the recording operation for your role");
  }

  private String externalDescription(String text) {
    if (text == null || text.isBlank() || text.length() > 2000)
      throw new ValidationException("Describe the external source of this record");
    return text.strip();
  }

  private java.time.Instant externalReceipt(java.time.Instant receivedAt) {
    if (receivedAt == null || receivedAt.isAfter(s.now()))
      throw new ValidationException("A non-future receipt time is required");
    return receivedAt;
  }

  Map<String, Object> initial(UUID id) {
    return s.one(
        "select c.*,b.user_id brand_user_id,ca.status campaign_status from collaboration c join"
            + " campaign ca on ca.id=c.campaign_id join brand_profile b on b.id=ca.brand_profile_id"
            + " where c.id=?",
        id);
  }

  void access(Map<String, Object> c, boolean brandOnly, Permission permission) {
    if (isBrand(c)) {
      Permissions.require(permission);
      deals.fresh(permission);
    } else {
      if (brandOnly || Permissions.actor().getRole() != Role.CREATOR)
        throw new ForbiddenException("Collaboration role or ownership required");
      Permissions.require(Permission.RESPOND_OWN_COOPERATION);
      deals.fresh(Permission.RESPOND_OWN_COOPERATION);
      if (!deals.canAccessCollaboration(actor(), uuid(c.get("id"))))
        throw new ForbiddenException("Current ownership of every channel required");
      deals.requireCreatorContractReady(uuid(c.get("id")));
    }
  }

  public Map<String, Object> lock(UUID id, boolean brandOnly, Permission permission) {
    s.one("select id from rbac_guard where id=1 for update");
    var first = initial(id);
    s.one("select id from \"user\" where id=? for update", actor());
    s.one("select id from campaign where id=? for update", first.get("campaign_id"));
    for (var r :
        s.db.queryForList(
            "select creator_id from collaboration_channel where collaboration_id=? order by"
                + " creator_id",
            id)) s.one("select id from creator where id=? for update", r.get("creator_id"));
    for (var r :
        s.db.queryForList(
            "select relationship_id from collaboration_channel where collaboration_id=? order by"
                + " relationship_id",
            id))
      s.one("select id from relationship where id=? for update", r.get("relationship_id"));
    s.optional("select id from cooperation_deal where collaboration_id=? for update", id);
    s.one("select id from collaboration where id=? for update", id);
    var c = initial(id);
    access(c, brandOnly, permission);
    return c;
  }

  public void progress(Map<String, Object> c) {
    if (!"IN_PROGRESS".equals(c.get("status")) || !"ACTIVE".equals(c.get("campaign_status")))
      throw conflict("An IN_PROGRESS collaboration in an ACTIVE campaign is required");
  }

  void revision(Map<String, Object> row, String key, long expected) {
    if (((Number) row.get(key)).longValue() != expected)
      throw conflict("Execution revision changed");
  }

  void changed(UUID id, String action) {
    changed(id, action, Map.of());
  }

  void dispatchCollaborationSync(UUID id) {
    if (realtimeNotificationService == null || id == null) return;
    realtimeNotificationService.sendEntitySyncAfterCommit(
        () ->
            s.db.queryForList(
                "select b.user_id from collaboration c"
                    + " join campaign ca on ca.id=c.campaign_id"
                    + " join brand_profile b on b.id=ca.brand_profile_id"
                    + " where c.id=? and b.user_id is not null"
                    + " union"
                    + " select m.user_id from collaboration_channel cc"
                    + " join creator cr on cr.id=cc.creator_id"
                    + " join creator_master m on m.id=cr.master_id"
                    + " where cc.collaboration_id=? and m.user_id is not null"
                    + " union"
                    + " select m.user_id from collaboration c"
                    + " join creator cr on cr.id=c.creator_id"
                    + " join creator_master m on m.id=cr.master_id"
                    + " where c.id=? and m.user_id is not null",
                UUID.class,
                id,
                id,
                id),
        "COLLABORATION",
        id);
  }

  void changed(UUID id, String action, Map<String, Object> details) {
    s.db.update(
        "update collaboration set execution_revision=execution_revision+1,updated_at=? where id=?",
        s.time(),
        id);
    var metadata = new LinkedHashMap<String, Object>();
    metadata.put("actorId", actor());
    metadata.putAll(details);
    audit.record(action, "COLLABORATION", id, null, metadata, null);
    dispatchCollaborationSync(id);
  }

  Map<String, Object> deliverable(UUID id, UUID d) {
    return s.one(
        "select * from collaboration_deliverable where id=? and collaboration_id=? for update",
        d,
        id);
  }

  ObjectNode view(UUID id) {
    var snapshot = s.json.<ObjectNode>valueToTree(history.snapshot(id));
    if ("PLANNED".equals(snapshot.path("status").asText())) {
      snapshot.put("hasFinalContract", deals.hasFinalContract(id));
      snapshot.put("econtractPending", s.optional("""
          select e.collaboration_id from cooperation_econtract e where e.collaboration_id=?
            and not exists (select 1 from effective_collaboration_contract c where c.collaboration_id=e.collaboration_id
                            and c.signing_method='ECONTRACT' and c.status='SIGNED')
          """, id).isPresent());
    }
    if (Permissions.actor().getRole() == Role.BRAND && "PLANNED".equals(snapshot.path("status").asText())
        && Permissions.has(Permission.MANAGE_OWN_RELATIONSHIP)) {
      s.optional("select * from cooperation_deal where collaboration_id=? and status='CONFIRMED'", id)
          .ifPresent(deal -> {
            snapshot.put("dealId", uuid(deal.get("id")).toString());
            snapshot.put("dealRevision", s.revision(deal));
            snapshot.put("assignmentStatus", deals.assignmentStatus(id, deal));
          });
    }
    return forActor(snapshot);
  }

  private ObjectNode forActor(JsonNode snapshot) {
    if (Permissions.actor().getRole() == Role.BRAND) {
      return ((ObjectNode) snapshot).put("videoSubmissionRequired", videos.required());
    }
    var result = select(snapshot, "committedKpis", "kpiResults", "totalKpis", "evaluatedKpis", "achievedKpis", "kpiAchievementRate", "id", "campaignId", "campaignStatus", "status", "agreedFee",
        "currency", "paymentStatus", "contractPolicy", "econtractPending", "hasFinalContract", "executionSource", "executionRevision", "managementMode", "completionMethod",
        "terminatedAt", "terminationReason", "terminationEvidence", "terminationMethod", "terminationAgreedAt", "exitRequests");
    result.put("videoSubmissionRequired", videos.required());
    var deliverables = result.putArray("deliverables");
    snapshot.path("deliverables").forEach(unit -> {
      var row = select(unit, "id", "creatorId", "contentType", "dueAt", "acceptanceChecklist",
          "maxRevisionRounds", "revisionRounds", "revision", "submissionRevision", "status");
      var submissions = row.putArray("submissions");
      unit.path("submissions").forEach(draft -> {
        var subNode = select(draft, "id", "revision",
            "url", "videoFileName", "videoSizeBytes", "source", "createdAt", "receivedAt", "sourceDescription");
        var draftComments = subNode.putArray("comments");
        draft.path("comments").forEach(comment -> draftComments.add(select(comment,
            "id", "submissionId", "timestampSeconds", "content", "actorRole", "authorName", "createdAt")));
        submissions.add(subNode);
      });
      var reviews = row.putArray("reviews");
      unit.path("reviews").forEach(review -> reviews.add(select(review, "id", "submissionRevision",
          "decision", "checklist", "reason", "createdAt")));
      var publications = row.putArray("publications");
      unit.path("publications").forEach(publication -> publications.add(select(publication, "id",
          "submissionRevision", "url", "earlyPublication", "exceptionAcknowledged", "source", "sourceDescription", "receivedAt")));
      deliverables.add(row);
    });
    var acceptances = result.putArray("acceptances");
    snapshot.path("acceptances").forEach(a -> acceptances.add(
        select(a, "id", "outcomeRevision", "acceptedAt", "reopenedAt")));
    var outcomes = result.putArray("outcomeRevisions");
    snapshot.path("outcomeRevisions").forEach(outcome -> {
      var row = select(outcome, "id", "revision", "source", "createdAt");
      var posts = row.putObject("payload").putArray("posts");
      outcome.path("payload").path("posts").forEach(post -> posts.add(select(post,
          "deliverableId", "submissionRevision", "periodStart", "periodEnd", "views", "clicks",
          "likes", "comments", "shares", "unavailableMetrics", "evidenceUrl",
          "collectionId", "metricSources", "collectedAt", "sourceDescription", "receivedAt", "recorderSource")));
      row.set("calculation", select(outcome.path("calculation"), "metricSource", "views", "clicks",
          "likes", "comments", "shares"));
      outcomes.add(row);
    });
    return result;
  }

  private ObjectNode select(JsonNode source, String... fields) {
    var result = s.json.createObjectNode();
    for (var field : fields) if (source.has(field)) result.set(field, source.get(field));
    return result;
  }

  private JsonNode replay(String scope, String key, Object request) {
    var receipt = deals.replay(scope, key, request);
    return receipt == null ? null : forActor(receipt);
  }
  List<Map<String,Object>> rows(UUID id){return history.units(id);}

  @Transactional(
      readOnly = true,
      isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
  public JsonNode read(UUID id) {
    var c = initial(id);
    access(c, false, Permission.MANAGE_OWN_COLLABORATION);
    return view(id);
  }

  public static String https(String value) {
    try {
      URI u = URI.create(value.trim());
      if (!"https".equalsIgnoreCase(u.getScheme())
          || u.getHost() == null
          || u.getUserInfo() != null
          || value.length() > 2000) throw new IllegalArgumentException();
      return new URI(
              "https",
              null,
              u.getHost().toLowerCase(Locale.ROOT),
              u.getPort(),
              u.getPath(),
              u.getQuery(),
              null)
          .toASCIIString();
    } catch (Exception e) {
      throw new ValidationException("Valid HTTPS URL required");
    }
  }

  public static String postKey(String platform, String url, String postId) {
    URI u = URI.create(https(url));
    String host = u.getHost().toLowerCase(Locale.ROOT);
    String canonical = null;
    if ("TIKTOK".equals(platform) && (host.equals("tiktok.com") || host.endsWith(".tiktok.com"))) {
      var m = java.util.regex.Pattern.compile("/video/([0-9]+)(?:/|$)").matcher(u.getPath());
      if (m.find()) canonical = m.group(1);
    } else if ("INSTAGRAM".equals(platform)
        && (host.equals("instagram.com") || host.endsWith(".instagram.com"))) {
      var m =
          java.util.regex.Pattern.compile("/(?:p|reel|tv)/([A-Za-z0-9_-]+)(?:/|$)")
              .matcher(u.getPath());
      if (m.find()) canonical = m.group(1);
    } else if ("FACEBOOK".equals(platform)
        && (host.equals("facebook.com") || host.endsWith(".facebook.com"))) {
      var m =
          java.util.regex.Pattern.compile("/(?:posts|videos|reel)/([0-9]+)(?:/|$)")
              .matcher(u.getPath());
      if (m.find()) canonical = m.group(1);
      if (canonical == null && u.getQuery() != null)
        for (String part : u.getQuery().split("&"))
          if (part.matches("(?:v|story_fbid)=[0-9]+"))
            canonical = part.substring(part.indexOf('=') + 1);
    }
    if (postId != null && !postId.isBlank()) {
      if (!postId.matches("[A-Za-z0-9_-]{1,100}") || canonical == null || !postId.equals(canonical))
        throw new ValidationException("Post ID must match the platform URL; otherwise omit postId");
    }
    if (canonical != null) return platform + ":ID:" + canonical;
    String path = u.getPath().replaceAll("/+$", "");
    // Strip known tracking parameters only; content-identifying query parameters are retained.
    String query = u.getRawQuery();
    if (query != null)
      query =
          Arrays.stream(query.split("&"))
              .filter(
                  v ->
                      !v.matches(
                          "(?i)(utm_[^=]*|fbclid|igshid|is_from_webapp|sender_device|web_id)($|=.*)"))
              .sorted()
              .collect(java.util.stream.Collectors.joining("&"));
    return platform
        + ":URL:"
        + u.getHost()
        + path
        + (query == null || query.isEmpty() ? "" : "?" + query);
  }

  @Transactional
  public JsonNode setupLegacy(UUID id, JsonNode body, String key) {
    body = canonical(body);
    var c = lock(id, true, Permission.MANAGE_OWN_COLLABORATION);
    String scope = "execution-plan:" + id;
    var cached = deals.replay(scope, key, body);
    if (cached != null) return cached;
    if (!"LEGACY".equals(c.get("execution_source"))
        || !Set.of("PLANNED", "IN_PROGRESS").contains(c.get("status")))
      throw conflict("Only unfinished legacy collaboration may record an execution plan");
    revision(c, "execution_revision", positive(body, "expectedRevision"));
    if (body.path("sourceDescription").asText().isBlank())
      throw new ValidationException("Legacy plan provenance required");
    snapshots.create(id, null, body.path("deliverables"), "BRAND_LEGACY_PLAN");
    audit.record(
        "LEGACY_EXECUTION_PLAN",
        "COLLABORATION",
        id,
        null,
        body,
        "Brand recorded existing terms; not historical consent");
    return deals.remembered(scope, key, body, view(id));
  }

  @Transactional
  public CollaborationVideoStorage.UploadGrant openVideo(UUID id, UUID d, ExecutionDtos.VideoUpload ask) {
    if (Permissions.actor().getRole() != Role.CREATOR) throw new ForbiddenException("Creator required");
    var c = lock(id, false, Permission.MANAGE_OWN_COLLABORATION);
    requireSubmissionReady(c, deliverable(id, d), ask.expectedRevision());
    return videos.open(d, actor(), ask);
  }

  @Transactional(readOnly = true)
  public CollaborationVideoStorage.Playback videoPlayback(UUID id, UUID d, UUID submission) {
    return videoPlayback(id, d, submission, 0);
  }

  @Transactional(readOnly = true)
  public CollaborationVideoStorage.Playback videoPlayback(
      UUID id, UUID d, UUID submission, int videoIndex) {
    access(initial(id), false, Permission.MANAGE_OWN_COLLABORATION);
    return videos.playback(id, d, submission, videoIndex);
  }

  private void requireSubmissionExists(UUID id, UUID d, UUID submissionId) {
    s.optional(
            "select s.id from collaboration_submission s"
                + " join collaboration_deliverable d on d.id=s.deliverable_id"
                + " where d.collaboration_id=? and d.id=? and s.id=?",
            id,
            d,
            submissionId)
        .orElseThrow(() -> new NotFoundException("Không tìm thấy bản nộp."));
  }

  private List<ExecutionDtos.SubmissionComment> querySubmissionComments(UUID submissionId) {
    return s.db.query(
        "select c.id,c.submission_id,c.timestamp_seconds,c.content,c.actor_role,"
            + "coalesce(bp.business_name, u.full_name) author_name,c.created_at,"
            + "coalesce(c.video_index, 0) video_index"
            + " from collaboration_submission_comment c"
            + " join \"user\" u on u.id=c.actor_id"
            + " left join brand_profile bp on bp.user_id=c.actor_id and c.actor_role='BRAND'"
            + " where c.submission_id=?"
            + " order by coalesce(c.video_index, 0) asc, c.timestamp_seconds asc, c.created_at asc, c.id asc",
        (rs, rowNum) ->
            new ExecutionDtos.SubmissionComment(
                rs.getObject("id", UUID.class),
                rs.getObject("submission_id", UUID.class),
                rs.getInt("timestamp_seconds"),
                rs.getString("content"),
                rs.getString("actor_role"),
                rs.getString("author_name"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getInt("video_index")),
        submissionId);
  }

  @Transactional(readOnly = true)
  public List<ExecutionDtos.SubmissionComment> submissionComments(
      UUID id, UUID d, UUID submissionId) {
    access(initial(id), false, Permission.MANAGE_OWN_COLLABORATION);
    requireSubmissionExists(id, d, submissionId);
    return querySubmissionComments(submissionId);
  }

  @Transactional
  public ExecutionDtos.SubmissionComment addSubmissionComment(
      UUID id,
      UUID d,
      UUID submissionId,
      ExecutionDtos.CreateSubmissionComment body,
      String key) {
    var c = lock(id, false, Permission.MANAGE_OWN_COLLABORATION);
    if (!"IN_PROGRESS".equals(c.get("status"))) {
      throw conflict("Chỉ có thể gắn góp ý khi hợp tác đang thực hiện.");
    }
    requireSubmissionExists(id, d, submissionId);
    String content = body.content() == null ? "" : body.content().strip();
    if (content.isEmpty() || content.length() > 2000) {
      throw new ValidationException("Nội dung góp ý không được để trống và tối đa 2000 ký tự.");
    }
    int timestampSeconds = body.timestampSeconds();
    int videoIndex = body.videoIndex() == null ? 0 : body.videoIndex();
    if (videoIndex < 0) {
      throw new ValidationException("Chỉ số video nháp không hợp lệ.");
    }
    if (videoIndex > 0
        && s.optional(
                "select id from collaboration_submission_video where submission_id=? and sort_order=?",
                submissionId,
                videoIndex)
            .isEmpty()) {
      throw new ValidationException("Không tìm thấy video nháp tương ứng để gắn góp ý.");
    }
    String scope = "submission-comment:" + submissionId;
    if (key != null && !key.isBlank()) {
      var cached = deals.replay(scope, key, body);
      if (cached != null) {
        return s.json.convertValue(cached, ExecutionDtos.SubmissionComment.class);
      }
    }
    UUID commentId = UUID.randomUUID();
    String role = Permissions.actor().getRole().name();
    var now = s.time();
    s.db.update(
        "insert into collaboration_submission_comment"
            + " (id,submission_id,actor_id,actor_role,timestamp_seconds,content,created_at,video_index)"
            + " values(?,?,?,?,?,?,?,?)",
        commentId,
        submissionId,
        actor(),
        role,
        timestampSeconds,
        content,
        now,
        videoIndex);
    audit.record(
        "SUBMISSION_COMMENT_ADDED",
        "COLLABORATION",
        id,
        null,
        Map.of(
            "deliverableId", d,
            "submissionId", submissionId,
            "commentId", commentId,
            "timestampSeconds", timestampSeconds,
            "videoIndex", videoIndex),
        null);
    dispatchCollaborationSync(id);
    var created =
        querySubmissionComments(submissionId).stream()
            .filter(item -> commentId.equals(item.id()))
            .findFirst()
            .orElseThrow();
    if (key != null && !key.isBlank()) {
      deals.remembered(scope, key, body, created);
    }
    return created;
  }

  private void requireSubmissionReady(Map<String, Object> c, Map<String, Object> row, long revision) {
    progress(c);
    revision(row, "revision", revision);
    if ("SUBMITTED".equals(row.get("status")))
      throw conflict("Review the pending submission before replacing it");
  }

  @Transactional
  public JsonNode submit(UUID id, UUID d, ExecutionDtos.Submission r, String key) {
    return submitRecorded(id, d, r, key, false, null);
  }

  @Transactional
  public JsonNode submitExternal(UUID id, UUID d, FlexibleDtos.ExternalSubmission r, String key) {
    return submitRecorded(id, d, new ExecutionDtos.Submission(r.expectedRevision(), r.url(),
        "BRAND_EXTERNAL", externalDescription(r.sourceDescription()), null), key, true, r.receivedAt());
  }

  private JsonNode submitRecorded(UUID id, UUID d, ExecutionDtos.Submission r, String key,
      boolean external, java.time.Instant receivedAt) {
    var c = lock(id, false, Permission.MANAGE_OWN_COLLABORATION);
    requireRecorder(c, external);
    if (external) externalReceipt(receivedAt);
    String scope = "submission:" + d;
    Object request = external ? Map.of("submission", r, "receivedAt", receivedAt) : r;
    var old = replay(scope, key, request);
    if (old != null) return old;
    var row = deliverable(id, d);
    requireSubmissionReady(c, row, r.expectedRevision());
    boolean hasUploads = r.uploadId() != null || (r.uploadIds() != null && !r.uploadIds().isEmpty());
    if (!external && (r.sourceDescription() != null
        || (r.source() != null && !"CREATOR_PORTAL".equals(r.source()))
        || (!hasUploads && !"CREATOR_PORTAL".equals(r.source()))))
      throw new ValidationException("Submission source/provenance does not match actor");

    List<UUID> resolvedUploads = List.of();
    if (r.uploadIds() != null && !r.uploadIds().isEmpty()) {
      if (r.uploadIds().size() > CollaborationVideo.MAX_VIDEOS_PER_SUBMISSION) {
        throw new ValidationException(
            "Tối đa " + CollaborationVideo.MAX_VIDEOS_PER_SUBMISSION + " video cho mỗi lần nộp bản nháp.");
      }
      if (r.uploadIds().stream().anyMatch(Objects::isNull)) {
        throw new ValidationException("Tệp video bản nháp không hợp lệ.");
      }
      if (new HashSet<>(r.uploadIds()).size() != r.uploadIds().size()) {
        throw new ValidationException("Danh sách video bản nháp có tệp bị trùng.");
      }
      if (r.uploadId() != null && !r.uploadId().equals(r.uploadIds().get(0))) {
        throw new ValidationException("Mã video chính không khớp với danh sách video nháp.");
      }
      resolvedUploads = List.copyOf(r.uploadIds());
    } else if (r.uploadId() != null) {
      resolvedUploads = List.of(r.uploadId());
    }

    String url = null;
    List<String> resolvedUrls = List.of();
    if (!resolvedUploads.isEmpty()) {
      if (r.url() != null || (r.urls() != null && !r.urls().isEmpty())) {
        throw new ValidationException("Chỉ gửi tệp video cho bản nộp mới.");
      }
      for (UUID uid : resolvedUploads) {
        videos.validateSubmission(uid, d, actor(), r.expectedRevision());
      }
    } else if (!external && videos.required()) {
      throw new BusinessException(ErrorCode.COLLABORATION_VIDEO_REQUIRED,
          "Hãy tải lại trang và nộp tệp video MP4.");
    } else if (!external && r.urls() != null && !r.urls().isEmpty()) {
      if (r.urls().size() > CollaborationVideo.MAX_VIDEOS_PER_SUBMISSION) {
        throw new ValidationException(
            "Tối đa " + CollaborationVideo.MAX_VIDEOS_PER_SUBMISSION + " link cho mỗi lần nộp bản nháp.");
      }
      List<String> normalized = new ArrayList<>(r.urls().size());
      for (String rawUrl : r.urls()) {
        if (rawUrl == null || rawUrl.isBlank()) {
          throw new ValidationException("Link bản nháp không được để trống.");
        }
        String cleanUrl = https(rawUrl);
        if (!normalized.contains(cleanUrl)) {
          normalized.add(cleanUrl);
        }
      }
      if (r.url() != null && !https(r.url()).equals(normalized.get(0))) {
        throw new ValidationException("Link bản nháp chính không khớp danh sách link.");
      }
      resolvedUrls = List.copyOf(normalized);
      url = resolvedUrls.get(0);
    } else {
      if (r.url() == null) throw new ValidationException("Submission URL required");
      url = https(r.url());
      resolvedUrls = List.of(url);
    }

    long rev = ((Number) row.get("submission_revision")).longValue() + 1;
    UUID submissionId = UUID.randomUUID();
    var submittedAt = s.time();
    UUID primaryUploadId = resolvedUploads.isEmpty() ? null : resolvedUploads.get(0);
    String draftUrlsJson = resolvedUrls.size() > 1 ? s.encode(resolvedUrls) : null;
    s.db.update(
        "insert into collaboration_submission "
            + "(id,deliverable_id,revision,url,actor_id,source,source_description,created_at,video_upload_id,received_at,draft_urls)"
            + " values(?,?,?,?,?,?,?,?,?,?,?::jsonb)",
        submissionId,
        d,
        rev,
        url,
        actor(),
        external ? "BRAND_EXTERNAL" : "CREATOR_PORTAL",
        external ? r.sourceDescription() : null,
        submittedAt,
        primaryUploadId,
        external ? java.sql.Timestamp.from(receivedAt) : null,
        draftUrlsJson);
    for (int i = 0; i < resolvedUploads.size(); i++) {
      s.db.update(
          "insert into collaboration_submission_video"
              + " (id,submission_id,video_upload_id,sort_order,created_at)"
              + " values(?,?,?,?,?)",
          UUID.randomUUID(),
          submissionId,
          resolvedUploads.get(i),
          i,
          submittedAt);
    }
    s.db.update(
        "update collaboration_deliverable set"
            + " revision=revision+1,submission_revision=?,status='SUBMITTED' where id=?",
        rev,
        d);
    changed(id, "CONTENT_SUBMITTED", Map.of("deliverableId", d, "submissionRevision", rev));
    if (!external && notificationService != null && c.get("brand_user_id") != null) {
      String contentType = Objects.toString(row.get("content_type"), "ấn phẩm");
      notificationService.createAndDispatch(
          uuid(c.get("brand_user_id")),
          com.influencermatch.backend.notification.enums.NotificationType.CONTENT_DRAFT_SUBMITTED,
          "Creator nộp bản nháp nội dung",
          "Creator vừa nộp bản nháp lần " + rev + " cho hạng mục " + contentType + ". Vui lòng xem xét và phản hồi.",
          "COLLABORATION",
          id);
    }
    return deals.remembered(scope, key, request, view(id));
  }

  @Transactional
  public JsonNode decide(UUID id, UUID d, ExecutionDtos.Decision r, String key) {
    var c = lock(id, true, Permission.MANAGE_OWN_COLLABORATION);
    String scope = "content-review:" + d;
    var old = deals.replay(scope, key, r);
    if (old != null) return old;
    progress(c);
    var row = deliverable(id, d);
    revision(row, "revision", r.expectedRevision());
    revision(row, "submission_revision", r.submissionRevision());
    if (!"SUBMITTED".equals(row.get("status"))) throw conflict("A pending submission is required");
    boolean approved = "APPROVE".equals(r.decision());
    if (approved) {
      var required = s.decode(row.get("acceptance_checklist"));
      Set<String> selected = new HashSet<>(r.completedChecklist());
      if (selected.size() != r.completedChecklist().size())
        throw new ValidationException("Duplicate checklist item");
      Set<String> expected = new HashSet<>();
      required.forEach(v -> expected.add(v.asText()));
      if (!selected.equals(expected))
        throw new ValidationException("Every required checklist item must be satisfied");
    } else {
      if (!"REQUEST_CHANGES".equals(r.decision()) || r.reason() == null || r.reason().isBlank())
        throw new ValidationException("Revision reason required");
      if (((Number) row.get("revision_rounds")).intValue()
          >= ((Number) row.get("max_revision_rounds")).intValue())
        throw conflict("Negotiated revision limit reached");
    }
    s.db.update(
        "insert into collaboration_content_review values(?,?,?,?,?::jsonb,?,?,?)",
        UUID.randomUUID(),
        d,
        r.submissionRevision(),
        r.decision(),
        s.encode(r.completedChecklist()),
        r.reason(),
        actor(),
        s.time());
    s.db.update(
        "update collaboration_deliverable set"
            + " revision=revision+1,status=?,revision_rounds=revision_rounds+? where id=?",
        approved ? "APPROVED" : "CHANGES_REQUESTED",
        approved ? 0 : 1,
        d);
    changed(
        id,
        approved ? "CONTENT_APPROVED" : "CONTENT_CHANGES_REQUESTED",
        Map.of("deliverableId", d, "submissionRevision", r.submissionRevision()));
    if (notificationService != null) {
      s.optional(
              "select m.user_id from creator cr join creator_master m on m.id=cr.master_id where cr.id=?",
              c.get("creator_id"))
          .map(u -> uuid(u.get("user_id")))
          .ifPresent(creatorUserId -> {
            String contentType = Objects.toString(row.get("content_type"), "ấn phẩm");
            if (approved) {
              notificationService.createAndDispatch(
                  creatorUserId,
                  com.influencermatch.backend.notification.enums.NotificationType.CONTENT_DRAFT_APPROVED,
                  "Nhãn hàng đã duyệt bản nháp",
                  "Bản nháp lần " + r.submissionRevision() + " cho hạng mục " + contentType + " đã được nhãn hàng phê duyệt.",
                  "COLLABORATION",
                  id);
            } else {
              notificationService.createAndDispatch(
                  creatorUserId,
                  com.influencermatch.backend.notification.enums.NotificationType.CONTENT_CHANGE_REQUESTED,
                  "Nhãn hàng yêu cầu chỉnh sửa bản nháp",
                  "Nhãn hàng yêu cầu chỉnh sửa bản nháp (" + contentType + "): " + r.reason().strip(),
                  "COLLABORATION",
                  id);
            }
          });
    }
    return deals.remembered(scope, key, r, view(id));
  }

  @Transactional
  public JsonNode publish(UUID id, UUID d, ExecutionDtos.Publication r, String key) {
    return publishRecorded(id, d, r, key, false, null, null);
  }

  @Transactional
  public JsonNode publishExternal(UUID id, UUID d, FlexibleDtos.ExternalPublication r, String key) {
    return publishRecorded(id, d, new ExecutionDtos.Publication(r.expectedRevision(), r.submissionRevision(),
        r.url(), null, false, null), key, true, externalDescription(r.sourceDescription()), externalReceipt(r.receivedAt()));
  }

  private JsonNode publishRecorded(UUID id, UUID d, ExecutionDtos.Publication r, String key,
      boolean external, String description, java.time.Instant receivedAt) {
    var c = lock(id, false, Permission.MANAGE_OWN_COLLABORATION);
    if (external || !isBrand(c)) requireRecorder(c, external);
    boolean brand = isBrand(c) && !external;
    if (brand != r.acknowledgeException() || (!brand && r.exceptionReason() != null
        && !r.exceptionReason().isBlank()))
      throw new ForbiddenException("Creator records publication and Brand acknowledges exceptions");
    String scope = "publication:" + d;
    Object request = external ? Map.of("publication", r, "sourceDescription", description, "receivedAt", receivedAt) : r;
    var old = replay(scope, key, request);
    if (old != null) return old;
    progress(c);
    var row = deliverable(id, d);
    revision(row, "revision", r.expectedRevision());
    revision(row, "submission_revision", r.submissionRevision());
    if (r.submissionRevision() < 1) throw conflict("Submission required");
    var existing =
        s.optional(
            "select * from collaboration_publication where deliverable_id=? and"
                + " submission_revision=?",
            d,
            r.submissionRevision());
    String platform =
        s.one("select platform from creator where id=?", row.get("creator_id"))
            .get("platform")
            .toString();
    String url = https(r.url());
    boolean early = !"APPROVED".equals(row.get("status"));
    if (brand && (r.exceptionReason() == null || r.exceptionReason().isBlank()))
      throw new ValidationException("An exception acknowledgement requires a reason");
    if (existing.isPresent()) {
      var p = existing.get();
      if (!Boolean.TRUE.equals(p.get("early_publication"))
          || Boolean.TRUE.equals(p.get("exception_acknowledged"))
          || !r.acknowledgeException()
          || !url.equals(p.get("url"))
          || (r.postId() != null && !postKey(platform, url, r.postId()).equals(p.get("post_key"))))
        throw conflict("Publication already recorded or exception unavailable");
      s.db.update(
          "update collaboration_publication set"
              + " exception_acknowledged=true,exception_reason=?,exception_acknowledged_by=?,exception_acknowledged_at=?"
              + " where id=?",
          r.exceptionReason(),
          actor(),
          s.time(),
          p.get("id"));
    } else {
      if (brand) throw conflict("Creator must record the publication first");
      insertPublication(id, d, r.submissionRevision(), url, postKey(platform, url, r.postId()), early);
      if (external) tagExternalPublication(d, r.submissionRevision(), description, receivedAt);
    }
    s.db.update("update collaboration_deliverable set revision=revision+1 where id=?", d);
    changed(
        id,
        "PUBLICATION_RECORDED",
        Map.of("deliverableId", d, "submissionRevision", r.submissionRevision()));
    return deals.remembered(scope, key, request, view(id));
  }

  private void insertPublication(UUID id, UUID deliverable, long submission, String url,
      String post, boolean early) {
    if (s.db.queryForObject(
            "select count(*) from collaboration_publication p join collaboration_deliverable d on"
                + " d.id=p.deliverable_id where d.collaboration_id=? and p.post_key=? and"
                + " p.deliverable_id<>?",
            Long.class, id, post, deliverable)
        > 0) throw conflict("Post already belongs to another deliverable");
    s.db.update(
        "insert into collaboration_publication(id,deliverable_id,submission_revision,url,post_key,"
            + "early_publication,exception_acknowledged,actor_id,created_at) values(?,?,?,?,?,?,false,?,?)",
        UUID.randomUUID(), deliverable, submission, url, post, early, actor(), s.time());
  }

  JsonNode canonical(JsonNode node) {
    if (node.isObject()) {
      var out = s.json.createObjectNode();
      var names = new TreeSet<String>();
      node.fieldNames().forEachRemaining(names::add);
      for (String name : names) out.set(name, canonical(node.get(name)));
      return out;
    }
    if (node.isArray()) {
      var out = s.json.createArrayNode();
      node.forEach(value -> out.add(canonical(value)));
      return out;
    }
    return node;
  }

  void fields(JsonNode body, Set<String> allowed) {
    if (!body.isObject()) throw new ValidationException("JSON object required");
    body.fieldNames()
        .forEachRemaining(
            k -> {
              if (!allowed.contains(k))
                throw new ValidationException("Unsupported outcome field: " + k);
            });
  }

  long positive(JsonNode body, String field) {
    var v = body.path(field);
    if (!v.isIntegralNumber() || !v.canConvertToLong() || v.longValue() < 1)
      throw new ValidationException(field + " must be a positive integer");
    return v.longValue();
  }

  private static final List<String> FINANCE_FIELDS = List.of("costs", "currency", "gmv", "revenue",
      "periodStart", "periodEnd", "financialEvidence", "financialConfirmed");

  private void tagExternalPublication(UUID deliverable, long revision, String description, java.time.Instant receivedAt) {
    s.db.update("update collaboration_publication set source='BRAND_EXTERNAL',source_description=?,received_at=?"
        + " where deliverable_id=? and submission_revision=?", description, java.sql.Timestamp.from(receivedAt), deliverable, revision);
  }

  private static final List<String> METRICS = List.of("views", "clicks", "likes", "comments", "shares");
  private static final Set<String> MEASUREMENT_FIELDS = Set.of(
      "deliverableId", "submissionRevision", "periodStart", "periodEnd", "evidenceUrl",
      "views", "clicks", "likes", "comments", "shares", "unavailableMetrics",
      "collectionId", "metricSources", "collectedAt", "sourceDescription", "receivedAt", "recordedBy", "recorderSource");

  @Transactional
  public JsonNode deliverableOutcome(UUID id, UUID deliverableId, JsonNode request, String key) {
    return deliverableOutcomeRecorded(id, deliverableId, request, key, false);
  }

  @Transactional
  public JsonNode deliverableOutcomeExternal(UUID id, UUID deliverableId, JsonNode request, String key) {
    return deliverableOutcomeRecorded(id, deliverableId, request, key, true);
  }

  private JsonNode deliverableOutcomeRecorded(UUID id, UUID deliverableId, JsonNode request, String key, boolean external) {
    var c = lock(id, false, Permission.RECORD_OWN_OUTCOME);
    requireRecorder(c, external);
    java.time.Instant receivedAt = null;
    if (external) {
      Permissions.require(Permission.MANAGE_OWN_COLLABORATION);
      deals.fresh(Permission.MANAGE_OWN_COLLABORATION);
      if (!request.path("sourceDescription").isTextual()) throw new ValidationException("External source description required");
      externalDescription(request.path("sourceDescription").asText());
      try {
        receivedAt = externalReceipt(java.time.Instant.parse(request.path("receivedAt").asText()));
      } catch (java.time.format.DateTimeParseException ex) {
        throw new ValidationException("A valid non-future receipt time is required");
      }
    }
    var body = canonical(request);
    String scope = "deliverable-outcome:" + id + ":" + deliverableId;
    if (body.toString().length() > 1000000) throw new ValidationException("Invalid outcome body");
    var allowed = new HashSet<>(MEASUREMENT_FIELDS);
    allowed.removeAll(Set.of("deliverableId", "metricSources", "collectedAt", "recordedBy", "recorderSource"));
    if (!external) allowed.removeAll(Set.of("sourceDescription", "receivedAt"));
    allowed.addAll(List.of("expectedRevision", "url", "reason"));
    fields(body, allowed);
    var old = replay(scope, key, body);
    if (old != null) return old;
    progress(c);
    revision(c, "execution_revision", positive(body, "expectedRevision"));
    var unit = deliverable(id, deliverableId);
    long submission = positive(body, "submissionRevision");
    revision(unit, "submission_revision", submission);
    if (!"APPROVED".equals(unit.get("status"))) throw conflict("Deliverable must be approved before recording KPI");

    var previous = latestOutcome(id);
    var oldPayload = outcomePayload(previous);
    var post = s.json.createObjectNode().put("deliverableId", deliverableId.toString());
    copyFields(body, post, MEASUREMENT_FIELDS);
    if (external) post.put("sourceDescription", externalDescription(body.path("sourceDescription").asText()))
        .put("receivedAt", receivedAt.toString());
    requireCompleteMetrics(post);
    boolean editing = hasMeasurement(oldPayload, post);
    String reason = outcomeReason(body, editing, "Ghi nhận kết quả bài đăng lần đầu");

    var existing = publication(deliverableId, submission);
    if (existing.isEmpty()) {
      if (!body.path("url").isTextual()) throw new ValidationException("Publication URL required");
      String url = https(body.path("url").asText());
      String platform = s.one("select platform from creator where id=?", unit.get("creator_id"))
          .get("platform").toString();
      insertPublication(id, deliverableId, submission, url, postKey(platform, url, null), false);
      if (external) tagExternalPublication(deliverableId, submission, post.path("sourceDescription").asText(), receivedAt);
      s.db.update("update collaboration_deliverable set revision=revision+1 where id=?", deliverableId);
      changed(id, "PUBLICATION_RECORDED", Map.of("deliverableId", deliverableId, "submissionRevision", submission));
    } else if (body.has("url")
        && (!body.path("url").isTextual() || !https(body.path("url").asText()).equals(existing.get().get("url")))) {
      throw conflict("Publication already recorded with a different link");
    }

    var payload = s.json.createObjectNode();
    copyFields(oldPayload, payload, FINANCE_FIELDS);
    copyFields(oldPayload, payload, List.of("resultNote"));
    mergeMeasurements(id, payload, oldPayload, List.of(post));
    return persistOutcome(id, previous, payload, reason, false, Set.of(deliverableId), scope, key, body);
  }

  @Transactional
  public JsonNode outcome(UUID id, JsonNode body, String key) {
    if (Permissions.actor().getRole() != Role.CREATOR) throw new ForbiddenException("Creator required");
    requireRecorder(initial(id), false);
    return recordOutcome(id, canonical(body), key, false);
  }

  @Transactional
  public JsonNode finance(UUID id, JsonNode body, String key) {
    return recordOutcome(id, canonical(body), key, true);
  }

  private JsonNode recordOutcome(UUID id, JsonNode body, String key, boolean finance) {
    var c = lock(id, finance, Permission.RECORD_OWN_OUTCOME);
    String scope = (finance ? "outcome-finance:" : "outcome:") + id;
    if (finance && body.has("posts")) throw new ForbiddenException("Only Creator may record KPI");
    if (!finance && FINANCE_FIELDS.stream().anyMatch(body::has))
      throw new ForbiddenException("Only Brand may record finances");
    var old = replay(scope, key, body);
    if (old != null) return old;
    progress(c);
    revision(c, "execution_revision", positive(body, "expectedRevision"));
    if (!body.isObject() || body.toString().length() > 1000000)
      throw new ValidationException("Invalid outcome body");
    var allowed = new HashSet<>(Set.of("expectedRevision", "reason"));
    allowed.addAll(finance ? FINANCE_FIELDS : List.of("posts", "resultNote"));
    fields(body, allowed);
    if (body.hasNonNull("resultNote")
        && (!body.path("resultNote").isTextual()
            || body.path("resultNote").asText().length() > 2000))
      throw new ValidationException("Invalid outcome note");
    var previous = latestOutcome(id);
    var oldPayload = outcomePayload(previous);
    ObjectNode payload = s.json.createObjectNode();
    if (finance && !oldPayload.path("posts").isArray())
      throw conflict("Creator must record KPI before Brand adds finances");
    copyFields(finance ? oldPayload : body, payload, List.of("posts", "resultNote"));
    copyFields(finance ? body : oldPayload, payload, FINANCE_FIELDS);
    if (!finance && (!payload.path("posts").isArray() || payload.path("posts").isEmpty()))
      throw new ValidationException("Publication measurements required");
    boolean editing = finance && FINANCE_FIELDS.stream().anyMatch(oldPayload::has);
    var modifiedUnits = new HashSet<UUID>();
    if (!finance) {
      for (var post : payload.path("posts")) {
        requireCompleteMetrics(post);
        UUID unitId = measurementUnit(post);
        modifiedUnits.add(unitId);
        var allowedPost = new HashSet<>(MEASUREMENT_FIELDS);
        allowedPost.removeAll(Set.of("metricSources", "collectedAt", "recordedBy", "recorderSource", "sourceDescription", "receivedAt"));
        fields(post, allowedPost);
        var unit = deliverable(id, unitId);
        if (!"APPROVED".equals(unit.get("status")))
          throw conflict("Deliverable must be approved before recording KPI");
        editing |= hasMeasurement(oldPayload, post);
      }
      var submitted = new ArrayList<JsonNode>();
      payload.path("posts").forEach(submitted::add);
      mergeMeasurements(id, payload, oldPayload, submitted);
    }
    String reason = outcomeReason(body, editing,
        finance ? "Ghi nhận tài chính lần đầu" : "Ghi nhận kết quả bài đăng lần đầu");
    return persistOutcome(id, previous, payload, reason, finance, modifiedUnits, scope, key, body);
  }

  private Optional<Map<String, Object>> latestOutcome(UUID id) {
    return s.optional("select * from collaboration_outcome_revision where collaboration_id=? order by revision desc limit 1", id);
  }

  private JsonNode outcomePayload(Optional<Map<String, Object>> previous) {
    return previous.map(row -> s.decode(row.get("payload"))).orElse(s.json.nullNode());
  }

  private Optional<Map<String, Object>> publication(UUID deliverableId, long submission) {
    return s.optional("select * from collaboration_publication where deliverable_id=? and submission_revision=?",
        deliverableId, submission);
  }

  private boolean hasMeasurement(JsonNode payload, JsonNode post) {
    for (var existing : payload.path("posts")) {
      if (existing.path("deliverableId").equals(post.path("deliverableId"))
          && existing.path("submissionRevision").asLong() == post.path("submissionRevision").asLong()) return true;
    }
    return false;
  }

  private void mergeMeasurements(UUID id, ObjectNode payload, JsonNode oldPayload, List<JsonNode> submitted) {
    var currentRevisions = new HashMap<String, Long>();
    for (var row : rows(id))
      currentRevisions.put(row.get("id").toString(), ((Number) row.get("submission_revision")).longValue());
    var submittedIds = new HashSet<String>();
    for (var post : submitted) submittedIds.add(post.path("deliverableId").asText());
    var posts = payload.putArray("posts");
    for (var prior : oldPayload.path("posts")) {
      String priorId = prior.path("deliverableId").asText();
      if (!submittedIds.contains(priorId)
          && Objects.equals(currentRevisions.get(priorId), prior.path("submissionRevision").asLong())) {
        posts.add(prior);
      }
    }
    submitted.forEach(posts::add);
  }

  private UUID measurementUnit(JsonNode post) {
    try {
      return UUID.fromString(post.path("deliverableId").asText());
    } catch (IllegalArgumentException e) {
      throw new ValidationException("Deliverable ID required");
    }
  }

  private String outcomeReason(JsonNode body, boolean editing, String initialReason) {
    var reason = body.path("reason");
    if (reason.isTextual() && !reason.asText().isBlank() && reason.asText().length() <= 2000)
      return reason.asText().strip();
    if (!editing && (reason.isMissingNode() || reason.isNull())) return initialReason;
    throw new ValidationException("Outcome change reason required");
  }

  private void requireCompleteMetrics(JsonNode post) {
    if (!metricsDeclared(post)) throw new ValidationException(
        "Declare each KPI as a nonnegative integer or include its name in unavailableMetrics");
  }

  private boolean metricsDeclared(JsonNode post) {
    var unavailable = post.path("unavailableMetrics");
    Set<String> missing = new HashSet<>();
    if (!unavailable.isMissingNode()) {
      if (!unavailable.isArray()) return false;
      for (var metric : unavailable)
        if (!metric.isTextual() || !METRICS.contains(metric.asText()) || !missing.add(metric.asText()))
          return false;
    }
    for (String metric : METRICS) {
      var value = post.path(metric);
      if (missing.contains(metric)) {
        if (post.hasNonNull(metric)) return false;
      } else if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0) {
        return false;
      }
    }
    return true;
  }

  private JsonNode persistOutcome(UUID id, Optional<Map<String, Object>> previous, ObjectNode payload,
      String reason, boolean finance, Set<UUID> modifiedUnits, String scope, String key, JsonNode body) {
    var oldPayload = outcomePayload(previous);
    var recordedSources = new HashSet<String>();
    Set<String> posts = new HashSet<>();
    Set<UUID> units = new HashSet<>();
    for (var p : payload.path("posts")) {
      fields(p, MEASUREMENT_FIELDS);
      UUID d = measurementUnit(p);
      var row = deliverable(id, d);
      long submission = positive(p, "submissionRevision");
      if (submission != ((Number) row.get("submission_revision")).longValue())
        throw conflict("Measurement refers to a superseded submission");
      var publication = publication(d, submission)
          .orElseThrow(() -> conflict("Publication must be recorded before KPI"));
      if (modifiedUnits.contains(d)) {
        applyMetricProvenance(id, publication, (ObjectNode) p, priorMeasurement(oldPayload, p));
      }
      p.path("metricSources").forEach(source -> recordedSources.add(source.asText()));
      if (!p.path("metricSources").elements().hasNext() && p.hasNonNull("recorderSource"))
        recordedSources.add(p.path("recorderSource").asText());
      if (!units.add(d) || !posts.add(publication.get("post_key").toString()))
        throw new ValidationException("Duplicate publication measurement");
      if (p.hasNonNull("evidenceUrl")) https(p.path("evidenceUrl").asText());
    }
    if (payload.hasNonNull("financialEvidence")) https(payload.path("financialEvidence").asText());
    if (payload.has("financialConfirmed") && !payload.path("financialConfirmed").isBoolean())
      throw new ValidationException("financialConfirmed must be boolean");
    var calculation = OutcomeFinance.calculate(s.json, payload);
    String priorSource = previous.map(row -> row.get("source").toString()).orElse("SELF_REPORTED");
    String metricSource = recordedSources.size() > 1 ? "MIXED"
        : recordedSources.stream().findFirst().orElse(priorSource);
    calculation.put("metricSource", metricSource);
    if (finance && payload.path("financialConfirmed").asBoolean()
        && (!calculation.path("actualCost").isNumber()
            || calculation.path("actualCost").decimalValue().signum() <= 0))
      throw new ValidationException("Confirmed actual cost must be positive");
    long rev = previous.map(v -> ((Number) v.get("revision")).longValue() + 1).orElse(1L);
    s.db.update(
        "insert into"
            + " collaboration_outcome_revision(id,collaboration_id,revision,payload,calculation,actor_id,reason,created_at,source)"
            + " values(?,?,?,?::jsonb,?::jsonb,?,?,?,?)",
        UUID.randomUUID(),
        id,
        rev,
        payload.toString(),
        calculation.toString(),
        actor(),
        reason,
        s.time(),
        "BRAND_EXTERNAL_REPORTED".equals(metricSource) ? metricSource : "SELF_REPORTED");
    changed(id, finance ? "OUTCOME_FINANCE_RECORDED" : "OUTCOME_RECORDED", Map.of("outcomeRevision", rev));
    return deals.remembered(scope, key, body, view(id));
  }

  private void copyFields(JsonNode source, ObjectNode target, Collection<String> fields) {
    for (var field : fields) if (source.has(field)) target.set(field, source.get(field));
  }

  private JsonNode priorMeasurement(JsonNode payload, JsonNode post) {
    for (var prior : payload.path("posts")) {
      if (prior.path("deliverableId").equals(post.path("deliverableId"))
          && prior.path("submissionRevision").asLong() == post.path("submissionRevision").asLong())
        return prior;
    }
    return s.json.nullNode();
  }

  private void applyMetricProvenance(UUID collaboration, Map<String, Object> publication, ObjectNode post, JsonNode prior) {
    String recorderSource = Permissions.actor().getRole() == Role.BRAND ? "BRAND_EXTERNAL_REPORTED" : "SELF_REPORTED";
    post.put("recordedBy", actor().toString()).put("recorderSource", recorderSource);
    var sources = post.putObject("metricSources");
    post.remove("collectedAt");
    boolean samePeriod = prior.path("periodStart").equals(post.path("periodStart"))
        && prior.path("periodEnd").equals(post.path("periodEnd"));
    for (String metric : METRICS) {
      if (!post.hasNonNull(metric)) continue;
      var priorSource = prior.path("metricSources").path(metric);
      boolean sameValue = post.path(metric).equals(prior.path(metric));
      boolean sameObservation = !"PUBLIC_POST_CRAWL".equals(priorSource.asText())
          || prior.path("collectionId").equals(post.path("collectionId"));
      sources.put(metric, samePeriod && sameValue && sameObservation && priorSource.isTextual()
          ? priorSource.asText() : recorderSource);
    }
    if (!post.hasNonNull("collectionId")) return;
    UUID collection;
    try { collection = UUID.fromString(post.path("collectionId").asText()); }
    catch (IllegalArgumentException e) { throw new ValidationException("Invalid collection reference"); }
    var observation = s.one("select * from collaboration_post_metric_collection where id=?"
        + " and collaboration_id=? and publication_id=? and status='SUCCEEDED'",
        collection, collaboration, publication.get("id"));
    var counts = s.decode(observation.get("metrics"));
    for (String metric : List.of("views", "likes", "comments", "shares")) {
      if (!counts.hasNonNull(metric)) continue;
      if (!post.path(metric).isIntegralNumber() || counts.path(metric).longValue() != post.path(metric).longValue())
        throw new ValidationException("Collected counters must match the saved observation; remove collectionId to report edited values");
      sources.put(metric, "PUBLIC_POST_CRAWL");
    }
    post.put("collectedAt", ((java.sql.Timestamp) observation.get("collected_at")).toInstant().toString());
  }

  @Transactional
  public JsonNode accept(UUID id, ExecutionDtos.Accept r, String key) {
    var c = lock(id, true, Permission.RECORD_OWN_OUTCOME);
    String scope = "outcome-accept:" + id;
    var old = deals.replay(scope, key, r);
    if (old != null) return old;
    progress(c);
    if (s.optional("select id from collaboration_exit_request where collaboration_id=? and resolved_at is null", id).isPresent())
      throw conflict("Resolve the pending termination request before accepting the outcome");
    revision(c, "execution_revision", r.expectedRevision());
    var latest =
        s.optional(
                "select * from collaboration_outcome_revision where collaboration_id=? order by"
                    + " revision desc limit 1",
                id)
            .orElseThrow(() -> conflict("Record an outcome before acceptance"));
    revision(latest, "revision", r.outcomeRevision());
    var payload = s.decode(latest.get("payload"));
    var calc = s.decode(latest.get("calculation"));
    if (!payload.path("financialConfirmed").asBoolean()
        || !calc.path("actualCost").isNumber()
        || calc.path("actualCost").decimalValue().signum() <= 0
        || !"VND".equals(payload.path("currency").asText()))
      throw conflict("Brand must confirm positive VND actual costs");
    var units = rows(id);
    if (units.isEmpty()) throw conflict("Execution plan required");
    Set<String> measured = new HashSet<>();
    payload
        .path("posts")
        .forEach(
            p -> {
              if (metricsDeclared(p))
                measured.add(p.path("deliverableId").asText() + ":" + p.path("submissionRevision").asLong());
            });
    for (var d : units) {
      if (!"APPROVED".equals(d.get("status"))) throw conflict("All deliverables must be approved");
      var p =
          s.optional(
              "select * from collaboration_publication where deliverable_id=? and"
                  + " submission_revision=?",
              d.get("id"),
              d.get("submission_revision"));
      if (p.isEmpty()
          || Boolean.TRUE.equals(p.get().get("early_publication"))
              && !Boolean.TRUE.equals(p.get().get("exception_acknowledged"))
          || !measured.contains(d.get("id") + ":" + d.get("submission_revision")))
        throw conflict("Every current publication must have complete KPI and exceptions must be acknowledged");
    }
    s.db.update(
        "insert into"
            + " collaboration_outcome_acceptance(id,collaboration_id,outcome_revision,actor_id,accepted_at)"
            + " values(?,?,?,?,?)",
        UUID.randomUUID(),
        id,
        r.outcomeRevision(),
        actor(),
        s.time());
    s.db.update("update collaboration set status='AWAITING_REVIEW' where id=?", id);
    changed(id, "OUTCOME_ACCEPTED", Map.of("outcomeRevision", r.outcomeRevision()));
    return deals.remembered(scope, key, r, view(id));
  }

  @Transactional
  public JsonNode reopen(UUID id, ExecutionDtos.Reopen r, String key) {
    var c = lock(id, true, Permission.RECORD_OWN_OUTCOME);
    String scope = "outcome-reopen:" + id;
    var old = deals.replay(scope, key, r);
    if (old != null) return old;
    revision(c, "execution_revision", r.expectedRevision());
    if (!"AWAITING_REVIEW".equals(c.get("status")))
      throw conflict("Only accepted outcome awaiting review may reopen");
    s.db.update(
        "update collaboration_outcome_acceptance set reopened_at=?,reopen_reason=? where"
            + " collaboration_id=? and reopened_at is null",
        s.time(),
        r.reason(),
        id);
    s.db.update("update collaboration set status='IN_PROGRESS' where id=?", id);
    changed(id, "OUTCOME_REOPENED");
    return deals.remembered(scope, key, r, view(id));
  }

  @Transactional
  public JsonNode review(UUID id, ExecutionDtos.FinalReview r, String key) {
    var c = lock(id, true, Permission.RECORD_OWN_CREATOR_REVIEW);
    String scope = "execution-final-review:" + id;
    var old = deals.replay(scope, key, r);
    if (old != null) return old;
    revision(c, "execution_revision", r.expectedRevision());
    if (!"AWAITING_REVIEW".equals(c.get("status")))
      throw conflict("Accept outcome before final review");
    var accepted =
        s.one(
            "select * from collaboration_outcome_acceptance where collaboration_id=? and"
                + " reopened_at is null",
            id);
    revision(accepted, "outcome_revision", r.outcomeRevision());
    UUID outcome = persistAcceptedOutcome(id, r.outcomeRevision());
    UUID review = UUID.randomUUID();
    s.db.update(
        "insert into"
            + " creator_review(id,outcome_id,collaboration_id,reviewed_by_user_id,overall_rating,brand_fit_rating,would_collaborate_again,note,reviewed_at,review_tags,accepted_outcome_revision)"
            + " values(?,?,?,?,?,?,?,?,?,?::jsonb,?)",
        review,
        outcome,
        id,
        actor(),
        r.overallRating(),
        r.brandFitRating(),
        r.wouldCollaborateAgain(),
        r.note(),
        s.time(),
        s.encode(r.reviewTags()),
        r.outcomeRevision());
    var primaryPublication =
        s.optional(
            "select p.url from collaboration_publication p join collaboration_deliverable d on"
                + " d.id=p.deliverable_id where d.collaboration_id=? and d.creator_id=? and"
                + " p.submission_revision=d.submission_revision order by d.id limit 1",
            id,
            c.get("creator_id"));
    var completedAt = s.time();
    s.db.update(
        "update collaboration set status='COMPLETED',completion_method='WITH_REVIEW',completed_at=?,published_content_url=? where"
            + " id=?",
        completedAt,
        primaryPublication.map(p -> p.get("url")).orElse(null),
        id);
    recordCompletionEvidence(
        id,
        outcome,
        r.outcomeRevision(),
        review,
        r,
        (java.sql.Timestamp) accepted.get("accepted_at"));
    changed(
        id,
        "COLLABORATION_REVIEWED",
        Map.of("reviewId", review, "outcomeRevision", r.outcomeRevision()));
    return deals.remembered(scope, key, r, view(id));
  }

  void recordCompletionEvidence(
      UUID id,
      UUID outcomeId,
      long outcomeRevision,
      UUID reviewId,
      ExecutionDtos.FinalReview review,
      java.sql.Timestamp businessOccurredAt) {
    var collaboration = s.one(
        "select c.creator_id,c.master_id,c.management_mode,c.contract_policy,c.committed_kpi_type,"
            + "c.committed_kpi_target,c.committed_kpis,ca.brand_profile_id from collaboration c join campaign ca"
            + " on ca.id=c.campaign_id where c.id=?",
        id);
    var outcomeRevisionRow = s.one(
        "select source,payload,calculation from collaboration_outcome_revision"
            + " where collaboration_id=? and revision=?",
        id,
        outcomeRevision);
    var calculation = s.decode(outcomeRevisionRow.get("calculation"));
    var proof = s.json.createObjectNode()
        .put("evidenceSchemaVersion", "collaboration-completion-evidence-v1")
        .put("completionMethod", review == null ? "WITHOUT_REVIEW" : "WITH_REVIEW")
        .put("completionOccurredAt", businessOccurredAt.toInstant().toString())
        .put("brandProfileId", collaboration.get("brand_profile_id").toString())
        .put("contractPolicy", Objects.toString(collaboration.get("contract_policy"), "NONE"))
        .put("managementMode", collaboration.get("management_mode").toString())
        .put("outcomeRevision", outcomeRevision)
        .put("reviewerAuthenticated", review != null)
        .put("brandAccepted", true)
        .put("metricSource", calculation.path("metricSource").asText(Objects.toString(outcomeRevisionRow.get("source"), "SELF_REPORTED")));
    proof.set("outcome", s.decode(outcomeRevisionRow.get("payload")));
    proof.set("calculation", calculation);

    var deliverables = proof.putArray("deliverables");
    var rows = s.db.queryForList(
        "select d.id,d.submission_revision,"
            + "to_char(d.due_at at time zone 'UTC','YYYY-MM-DD\"T\"HH24:MI:SS.US\"Z\"') due_at,"
            + "a.source submission_source,"
            + "case when a.source='CREATOR_PORTAL' then"
            + " to_char(a.created_at at time zone 'UTC','YYYY-MM-DD\"T\"HH24:MI:SS.US\"Z\"')"
            + " else null end submitted_at"
            + " from collaboration_deliverable d left join collaboration_submission a"
            + " on a.deliverable_id=d.id and a.revision=d.submission_revision"
            + " where d.collaboration_id=? order by d.id",
        id);
    for (var row : rows) {
      var deliverable = deliverables.addObject();
      deliverable.put("deliverableId", row.get("id").toString());
      deliverable.put("dueAt", row.get("due_at").toString());
      deliverable.put("submissionRevision", ((Number) row.get("submission_revision")).longValue());
      if (row.get("submission_source") == null) deliverable.putNull("submissionSource");
      else deliverable.put("submissionSource", row.get("submission_source").toString());
      if (row.get("submitted_at") == null) deliverable.putNull("submittedAt");
      else deliverable.put("submittedAt", row.get("submitted_at").toString());
    }

    Object rawType = collaboration.get("committed_kpi_type");
    Object rawTarget = collaboration.get("committed_kpi_target");
    if (collaboration.get("committed_kpis") != null) {
      var stats = KpiMetrics.results(collaboration, calculation);
      stats.forEach((key,value) -> proof.set(key, s.json.valueToTree(value)));
      proof.put("kpiEvidenceQuality", Objects.toString(outcomeRevisionRow.get("source"), "SELF_REPORTED"));
    }
    if (rawType == null && !KpiMetrics.read(collaboration).isEmpty()) {
      proof.put("kpiStatus", proof.path("evaluatedKpis").asInt() > 0 ? "AVAILABLE" : "UNAVAILABLE");
    } else if (rawType == null || rawTarget == null) {
      proof.put("kpiStatus", "NOT_APPLICABLE");
    } else {
      String kpiType = rawType.toString();
      long target = ((Number) rawTarget).longValue();
      var actual = calculation.get(kpiType.toLowerCase(Locale.ROOT));
      proof.put("kpiType", kpiType);
      proof.put("kpiTarget", target);
      proof.put("kpiEvidenceQuality", Objects.toString(outcomeRevisionRow.get("source"), "SELF_REPORTED"));
      if (actual != null && actual.isNumber()) {
        proof.put("kpiStatus", "AVAILABLE");
        proof.set("kpiActual", actual.deepCopy());
      } else {
        proof.put("kpiStatus", "UNAVAILABLE");
        proof.putNull("kpiActual");
      }
    }

    if (review != null) {
      proof.put("overallRating", review.overallRating());
      proof.put("brandFitRating", review.brandFitRating());
      proof.put("wouldCollaborateAgain", review.wouldCollaborateAgain());
      proof.set("reviewTags", s.json.valueToTree(review.reviewTags()));
    }

    UUID historyId = UUID.randomUUID();
    s.db.update(
        "insert into historical_campaign(id,evidence_root_id,revision_number,schema_version,status,"
            + "business_occurred_at,creator_id,master_id,collaboration_id,outcome_id,evidence_type,"
            + "evidence_value,quality,recorded_at,source_review_id,source_revision,provenance)"
            + " values(?,?,1,'2.0','ACTIVE',?,?,?,?,?,'COLLABORATION_COMPLETION',?::jsonb,"
            + "'SELF_REPORTED',?,?,1,'BRAND_ACCEPTED')",
        historyId,
        historyId,
        businessOccurredAt,
        collaboration.get("creator_id"),
        collaboration.get("master_id"),
        id,
        outcomeId,
        proof.toString(),
        s.time(),
        reviewId);
  }

  @Transactional
  public JsonNode legacyReview(UUID id, ExecutionDtos.LegacyReview r, String key) {
    var c = lock(id, true, Permission.RECORD_OWN_CREATOR_REVIEW);
    String scope = "execution-legacy-review:" + id;
    var old = deals.replay(scope, key, r);
    if (old != null) return old;
    revision(c, "execution_revision", r.expectedRevision());
    if (!"LEGACY".equals(c.get("execution_source")) || !"COMPLETED".equals(c.get("status")))
      throw conflict("Historical completed collaboration required");
    if (s.db.queryForObject(
            "select count(*) from creator_review where collaboration_id=?", Long.class, id)
        > 0) throw conflict("Final review already exists");
    var outcome = s.one("select * from campaign_outcome where collaboration_id=?", id);
    UUID review = UUID.randomUUID();
    s.db.update(
        "insert into"
            + " creator_review(id,outcome_id,collaboration_id,reviewed_by_user_id,overall_rating,brand_fit_rating,would_collaborate_again,note,reviewed_at,review_tags)"
            + " values(?,?,?,?,?,?,?,?,?,?::jsonb)",
        review,
        outcome.get("id"),
        id,
        actor(),
        r.overallRating(),
        r.brandFitRating(),
        r.wouldCollaborateAgain(),
        r.note(),
        s.time(),
        s.encode(r.reviewTags()));
    var proof =
        s.json
            .createObjectNode()
            .put("legacyWorkflow", true)
            .put("reviewerAuthenticated", true)
            .put("brandAccepted", false)
            .put("metricSource", "LEGACY_UNVERIFIED")
            .put("overallRating", r.overallRating())
            .put("brandFitRating", r.brandFitRating());
    UUID histId = UUID.randomUUID();
    s.db.update(
        "insert into"
            + " historical_campaign(id,evidence_root_id,revision_number,schema_version,creator_id,master_id,collaboration_id,outcome_id,evidence_type,evidence_value,quality,recorded_at,business_occurred_at,source_review_id,source_revision,provenance,status)"
            + " values(?,?,1,'1.0',?,?,?,?,'COLLABORATION_REVIEW',?::jsonb,'SELF_REPORTED',?,?,?,1,'LEGACY_UNVERIFIED','ACTIVE')",
        histId,
        histId,
        c.get("creator_id"),
        c.get("master_id"),
        id,
        outcome.get("id"),
        proof.toString(),
        s.time(),
        s.time(),
        review);
    changed(id, "LEGACY_COLLABORATION_REVIEWED");
    return deals.remembered(scope, key, r, view(id));
  }

  UUID persistAcceptedOutcome(UUID id, long revision) {
    var out = s.one("select * from collaboration_outcome_revision where collaboration_id=? and revision=?", id, revision);
    var calc = s.decode(out.get("calculation"));
    var data = s.decode(out.get("payload"));
    var commitment = s.one(
        "select committed_kpi_type,committed_kpi_target,committed_kpis from collaboration where id=?", id);
    String kpiType = commitment.get("committed_kpi_type") == null
        ? null
        : commitment.get("committed_kpi_type").toString();
    Long kpiTarget = commitment.get("committed_kpi_target") == null
        ? null
        : ((Number) commitment.get("committed_kpi_target")).longValue();
    Long kpiActual = kpiType != null && calc.path(kpiType.toLowerCase(Locale.ROOT)).isNumber()
        ? calc.path(kpiType.toLowerCase(Locale.ROOT)).longValue()
        : null;
    var stats = KpiMetrics.results(commitment, calc);
    boolean multi = commitment.get("committed_kpis") != null;
    UUID outcome = s.optional("select id from campaign_outcome where collaboration_id=?", id)
        .map(v -> uuid(v.get("id"))).orElseGet(UUID::randomUUID);
    s.db.update("insert into campaign_outcome(id,collaboration_id,recorded_at,actual_fee,currency,revenue,roi,"
        + "evidence_quality,completed_at,views,clicks,likes,comments,shares,kpi_type,kpi_target,kpi_actual,kpi_results,kpi_achievement_rate)"
        + " values(?,?,?,?,'VND',?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?)"
        + " on conflict(collaboration_id) do update set actual_fee=excluded.actual_fee,currency='VND',"
        + "revenue=excluded.revenue,roi=excluded.roi,evidence_quality=excluded.evidence_quality,"
        + "recorded_at=excluded.recorded_at,completed_at=excluded.completed_at,views=excluded.views,"
        + "clicks=excluded.clicks,likes=excluded.likes,comments=excluded.comments,shares=excluded.shares,"
        + "kpi_type=excluded.kpi_type,kpi_target=excluded.kpi_target,kpi_actual=excluded.kpi_actual,"
        + "kpi_results=excluded.kpi_results,kpi_achievement_rate=excluded.kpi_achievement_rate",
        outcome, id, s.time(), decimal(calc,"actualCost"), decimal(data,"revenue"), legacyRoi(calc),
        out.get("source"), s.time(), longMetric(calc,"views"), longMetric(calc,"clicks"),
        longMetric(calc,"likes"), longMetric(calc,"comments"), longMetric(calc,"shares"),
        kpiType, kpiTarget, kpiActual, multi ? s.encode(stats.get("kpiResults")) : null,
        multi ? stats.get("kpiAchievementRate") : null);
    return outcome;
  }

  java.math.BigDecimal decimal(JsonNode node, String key) {
    return node.path(key).isNumber() ? node.path(key).decimalValue() : null;
  }

  java.math.BigDecimal legacyRoi(JsonNode node) {
    var value = decimal(node, "roi");
    return value != null && value.abs().compareTo(new java.math.BigDecimal("99999999.9999")) > 0
        ? null
        : value;
  }

  Long longMetric(JsonNode node, String key) {
    return node.path(key).isNumber() ? node.path(key).longValue() : null;
  }

  @Transactional
  public JsonNode reportPayment(UUID id, ExecutionDtos.PaymentReport body, String key) {
    var c = lock(id, true, Permission.MANAGE_OWN_COLLABORATION);
    String scope = "payment-report:" + id;
    if (key != null && !key.isBlank()) {
      var cached = deals.replay(scope, key, body);
      if (cached != null) return cached;
    }
    if (!Set.of("AWAITING_REVIEW", "COMPLETED").contains(Objects.toString(c.get("status"), ""))) {
      throw conflict("Chỉ có thể báo đã thanh toán sau khi nghiệm thu hợp tác.");
    }
    String currentPayment = Objects.toString(c.get("payment_status"), "PENDING");
    if ("PAID".equals(currentPayment)) {
      throw conflict("Khoản thanh toán này đã được Creator xác nhận đã nhận.");
    }
    if (!Set.of("PENDING", "DISPUTED", "PARTIALLY_PAID", "FAILED").contains(currentPayment)) {
      throw conflict("Trạng thái thanh toán hiện tại không cho phép báo lại.");
    }
    s.db.update(
        "update collaboration set payment_status='BRAND_REPORTED',updated_at=? where id=?",
        s.time(),
        id);
    var metadata = new LinkedHashMap<String, Object>();
    if (body.reference() != null && !body.reference().isBlank()) metadata.put("reference", body.reference().trim());
    if (body.note() != null && !body.note().isBlank()) metadata.put("note", body.note().trim());
    metadata.put("reportedAt", s.now().toString());
    audit.record("PAYMENT_BRAND_REPORTED", "COLLABORATION", id, null, metadata, null);
    dispatchCollaborationSync(id);
    if (notificationService != null) {
      s.optional(
              "select m.user_id from creator cr join creator_master m on m.id=cr.master_id where cr.id=?",
              c.get("creator_id"))
          .ifPresent(row -> {
            UUID creatorUserId = uuid(row.get("user_id"));
            if (creatorUserId != null) {
              notificationService.createAndDispatch(
                  creatorUserId,
                  com.influencermatch.backend.notification.enums.NotificationType.PAYMENT_SUCCESS,
                  "Thương hiệu đã báo chuyển khoản",
                  "Thương hiệu thông báo đã thanh toán thù lao ngoài hệ thống. Vui lòng kiểm tra và xác nhận đã nhận.",
                  "COLLABORATION",
                  id);
            }
          });
    }
    var response = view(id);
    return key != null && !key.isBlank() ? deals.remembered(scope, key, body, response) : response;
  }

  @Transactional
  public JsonNode confirmPayment(UUID id, ExecutionDtos.PaymentConfirmation body, String key) {
    if (Permissions.actor().getRole() != Role.CREATOR) {
      throw new ForbiddenException("Chỉ Creator mới có quyền xác nhận đã nhận thanh toán.");
    }
    var c = lock(id, false, Permission.RESPOND_OWN_COOPERATION);
    String scope = "payment-confirm:" + id;
    if (key != null && !key.isBlank()) {
      var cached = deals.replay(scope, key, body);
      if (cached != null) return cached;
    }
    String currentPayment = Objects.toString(c.get("payment_status"), "PENDING");
    if (!"BRAND_REPORTED".equals(currentPayment)) {
      throw conflict("Chỉ có thể xác nhận khi Thương hiệu đã thông báo chuyển khoản.");
    }
    boolean received = Boolean.TRUE.equals(body.received());
    String note = body.note() == null ? "" : body.note().trim();
    if (!received && note.isBlank()) {
      throw new ValidationException("Vui lòng ghi rõ lý do chưa nhận được thanh toán.");
    }
    String nextStatus = received ? "PAID" : "DISPUTED";
    s.db.update(
        "update collaboration set payment_status=?,updated_at=? where id=?",
        nextStatus,
        s.time(),
        id);
    var metadata = new LinkedHashMap<String, Object>();
    metadata.put("received", received);
    if (!note.isBlank()) metadata.put("note", note);
    metadata.put("confirmedAt", s.now().toString());
    audit.record(
        received ? "PAYMENT_CREATOR_CONFIRMED" : "PAYMENT_CREATOR_DISPUTED",
        "COLLABORATION",
        id,
        null,
        metadata,
        null);
    dispatchCollaborationSync(id);
    if (notificationService != null && c.get("brand_user_id") != null) {
      UUID brandUserId = uuid(c.get("brand_user_id"));
      notificationService.createAndDispatch(
          brandUserId,
          received
              ? com.influencermatch.backend.notification.enums.NotificationType.PAYMENT_SUCCESS
              : com.influencermatch.backend.notification.enums.NotificationType.COLLABORATION_COMPLETED,
          received ? "Creator xác nhận đã nhận thanh toán" : "Creator báo chưa nhận được thanh toán",
          received
              ? "Creator đã xác nhận nhận đủ thù lao cho hợp tác."
              : "Creator phản hồi chưa nhận được tiền: " + note,
          "COLLABORATION",
          id);
    }
    var response = view(id);
    return key != null && !key.isBlank() ? deals.remembered(scope, key, body, response) : response;
  }
}
