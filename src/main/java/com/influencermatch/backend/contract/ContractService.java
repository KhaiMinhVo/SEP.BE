package com.influencermatch.backend.contract;

import com.influencermatch.backend.cooperation.KpiMetrics;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencermatch.backend.audit.service.AuditService;
import com.influencermatch.backend.exception.*;
import com.influencermatch.backend.security.permission.*;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ContractService {
  private final JdbcTemplate db;
  private final ContractStorageService storage;
  private final AuditService audit;
  private final ObjectMapper mapper;
  private final ContractOtpService otp;
  private final com.influencermatch.backend.auth.service.VerificationEmailSender mail;
  @org.springframework.beans.factory.annotation.Value("${CREATOR_INVITATION_FRONTEND_BASE_URL:https://www.influencermatch.site}")
  private String frontend;

  private void own(UUID id) {
    Permissions.require(Permission.MANAGE_OWN_COLLABORATION);
    var rows = db.queryForList("""
        select c.id from collaboration c join cooperation_deal d on d.collaboration_id=c.id
        where c.id=? and d.brand_user_id=? for update of c
        """, id, Permissions.actor().getId());
    if (rows.isEmpty()) throw new ForbiddenException("Owned collaboration required");
  }

  private Optional<Map<String,Object>> effective(UUID id) {
    return db.queryForList("""
        select * from effective_collaboration_contract where collaboration_id=? for update
        """, id).stream().findFirst();
  }

  public record Summary(UUID id, String status, long documentVersion, long stateVersion, String extraTerms,
      JsonNode lockedTerms,String verificationLevel,String contactSource,String signingMethod) {}
  private Summary summary(Map<String,Object> row) {
    return new Summary((UUID)row.get("id"), (String)row.get("status"),
        ((Number)row.get("document_version")).longValue(), ((Number)row.get("state_version")).longValue(),
        (String)row.get("extra_terms"),readTerms(row), (String)row.get("verification_level"),
        (String)row.get("contact_source"),(String)row.get("signing_method"));
  }

  private JsonNode readTerms(Map<String,Object> row) {
    try { return mapper.readTree(row.get("locked_terms").toString()); }
    catch (IOException e) { throw new IllegalStateException("Invalid contract snapshot",e); }
  }

  private void requireReader(UUID collaboration) {
    if (Permissions.actor().getRole()==com.influencermatch.backend.user.enums.Role.CREATOR) {
      var owners=creator(collaboration);
      if (owners.size()!=1 || !Permissions.actor().getId().equals(owners.getFirst().get("id")))
        throw new ForbiddenException("Verified Creator required");
    } else own(collaboration);
  }

  @Transactional
  public Optional<Summary> detail(UUID collaboration) {
    requireReader(collaboration);
    return effective(collaboration).map(this::summary);
  }

  @Transactional(rollbackFor = Exception.class)
  public Summary draft(UUID collaboration, String extraTerms) throws IOException {
    own(collaboration);
    if (effective(collaboration).isPresent()) throw conflict("An effective contract already exists");
    var proposals = db.queryForList("""
        select distinct p.id,p.revision,p.fee,p.currency,p.terms,p.kpi_type,p.kpi_target,p.kpis::text as kpis,p.deliverables::text as items
        from collaboration_deliverable item join cooperation_proposal p on p.id=item.proposal_id
        join cooperation_deal d on p.deal_id=d.id and d.collaboration_id=item.collaboration_id
        where item.collaboration_id=? and item.proposal_id is not null
        """, collaboration);
    if (proposals.size()!=1) throw conflict("Confirmed proposal could not be identified");
    var proposal = proposals.getFirst();
    var terms = new LinkedHashMap<>(proposal);
    if (terms.get("kpis") != null) terms.put("kpis", mapper.readTree(terms.get("kpis").toString()));
    else terms.remove("kpis");
    JsonNode items = mapper.readTree((String)terms.remove("items"));
    terms.put("deliverables", items);
    var file=renderTerms(terms,extraTerms);
    UUID id = UUID.randomUUID();
    db.update("""
        insert into collaboration_contract(id,collaboration_id,proposal_id,proposal_revision,locked_terms,extra_terms,status,draft_key,draft_sha256)
        values(?,?,?,?,?::jsonb,?,'DRAFT',?,?)
        """, id, collaboration, proposal.get("id"), proposal.get("revision"), mapper.writeValueAsString(terms),
        extraTerms, file.key().toString(),file.sha256());
    audit.record("CONTRACT_DRAFT_CREATED","CONTRACT",id,null,Map.of("sha256",file.sha256()),null);
    return summary(effective(collaboration).orElseThrow());
  }

  @Transactional
  public byte[] file(UUID collaboration, UUID id) {
    requireReader(collaboration);
    var rows = db.queryForList("select * from collaboration_contract where collaboration_id=? and id=?", collaboration,id);
    if (rows.isEmpty()) throw new ForbiddenException("Owned contract required");
    var row=rows.getFirst();
    String prefix=row.get("final_key")==null?"draft":"final";
    return storage.read(new ContractStorageService.StoredPdf(UUID.fromString((String)row.get(prefix+"_key")),(String)row.get(prefix+"_sha256")));
  }

  private ContractStorageService.StoredPdf renderTerms(Map<String,Object> terms,String extraTerms) throws IOException {
    var lines = new ArrayList<String>();
    lines.add("Bản đề xuất " + terms.get("revision"));
    lines.add("Phí hợp tác: " + terms.get("fee") + " " + terms.get("currency"));
    if (terms.get("kpis") != null && !KpiMetrics.read(terms).isEmpty()) lines.add("KPI: " + KpiMetrics.describe(terms));
    else if (terms.get("kpi_type") != null) lines.add("KPI: " + terms.get("kpi_type") + " " + terms.get("kpi_target"));
    for (JsonNode item : mapper.valueToTree(terms.get("deliverables"))) {
      lines.add(item.path("quantity").asText() + " × " + item.path("contentType").asText() + " · " + item.path("dueAt").asText());
      lines.add("Kênh: " + item.path("creatorId").asText() + " · Số vòng sửa: " + item.path("maxRevisionRounds").asText());
      item.path("acceptanceChecklist").forEach(check -> lines.add(check.asText()));
    }
    lines.add((String)terms.get("terms"));
    lines.add(extraTerms);
    return storage.store(storage.render("Hợp đồng hợp tác", lines));
  }

  @Transactional(rollbackFor=Exception.class)
  public Summary edit(UUID collaboration,UUID id,long version,String extras) throws IOException {
    var row=locked(collaboration,id,version);
    if (!"DRAFT".equals(row.get("status"))) throw conflict("Draft required");
    Map<String,Object> terms=mapper.readValue(row.get("locked_terms").toString(),new com.fasterxml.jackson.core.type.TypeReference<>() {});
    var file=renderTerms(terms,extras);
    db.update("update collaboration_contract set extra_terms=?,document_version=document_version+1,state_version=state_version+1,draft_key=?,draft_sha256=? where id=?",
        extras,file.key().toString(),file.sha256(),id);
    audit.record("CONTRACT_DRAFT_UPDATED","CONTRACT",id,null,Map.of("sha256",file.sha256()),null);
    return summary(effective(collaboration).orElseThrow());
  }

  private Map<String,Object> locked(UUID collaboration, UUID id, long expected) {
    own(collaboration);
    var row = effective(collaboration).orElseThrow(() -> conflict("No effective contract"));
    if (!id.equals(row.get("id")) || expected != ((Number)row.get("state_version")).longValue())
      throw conflict("Contract has changed");
    return row;
  }

  @Transactional
  public Summary external(UUID collaboration, UUID id, long expected, byte[] pdf) {
    var row = locked(collaboration,id,expected);
    if (!"DRAFT".equals(row.get("status"))) throw conflict("Draft required");
    var file = storage.store(pdf);
    db.update("""
        update collaboration_contract set status='EXTERNAL_UPLOADED', signing_method='EXTERNAL_UPLOAD',
        verification_level='BRAND_UPLOADED_EXTERNAL', final_key=?,final_sha256=?,state_version=state_version+1 where id=?
        """,file.key().toString(),file.sha256(),id);
    audit.record("CONTRACT_EXTERNAL_UPLOADED","CONTRACT",id,null,Map.of("sha256",file.sha256()),null);
    return summary(effective(collaboration).orElseThrow());
  }

  @Transactional
  public void close(UUID collaboration, UUID id, long expected, String reason, boolean terminate) {
    var row = locked(collaboration,id,expected);
    if (terminate) throw conflict("Hãy dùng quy trình chấm dứt trong phần vận hành hợp tác.");
    if (!Set.of("DRAFT", "PENDING_BRAND", "PENDING_CREATOR").contains(row.get("status")))
      throw conflict("Action unavailable for this contract state");
    String next = "REVOKED";
    db.update("update collaboration_contract set status=?,termination_reason=?,state_version=state_version+1 where id=?",next,reason,id);
    db.update("update contract_guest_token set revoked_at=now() where contract_id=? and revoked_at is null",id);
    audit.record("CONTRACT_"+next,"CONTRACT",id,row.get("status"),next,reason);
  }

  @Transactional(rollbackFor=Exception.class)
  public byte[] certificate(UUID collaboration) throws IOException {
    own(collaboration);
    var c=db.queryForMap("select * from collaboration where id=?",collaboration);
    if (!"COMPLETED".equals(c.get("status"))) throw conflict("Completed collaboration required");
    var existing=db.queryForList("select file_key,sha256 from acceptance_certificate where collaboration_id=?",collaboration);
    if (!existing.isEmpty()) {
      var file=existing.getFirst();
      return storage.read(new ContractStorageService.StoredPdf(UUID.fromString((String)file.get("file_key")),(String)file.get("sha256")));
    }
    var parties=db.queryForMap("""
        select p.name,b.business_name from campaign p join brand_profile b on b.id=p.brand_profile_id where p.id=?
        """,c.get("campaign_id"));
    String campaignName = String.valueOf(parties.get("name"));
    String brandName = String.valueOf(parties.get("business_name"));

    List<String> channelLabels = new ArrayList<>();
    String creatorDisplay = "—";
    for (var channel:db.queryForList("""
        select cr.platform,cr.user_name,coalesce(nullif(trim(cr.display_name),''), '@'||cr.user_name) as display_name
        from creator cr join collaboration_channel ch on ch.creator_id=cr.id
        where ch.collaboration_id=? order by cr.platform,cr.user_name
        """,collaboration)) {
      channelLabels.add(channel.get("platform") + " · @" + channel.get("user_name"));
      if ("—".equals(creatorDisplay) && channel.get("display_name") != null) {
        creatorDisplay = String.valueOf(channel.get("display_name"));
      }
    }

    var contract=effective(collaboration).filter(r -> Set.of("SIGNED","EXTERNAL_UPLOADED").contains(r.get("status")));
    String contractSummary = contract.map(r -> translateVerificationLevel(String.valueOf(r.get("verification_level")))).orElse("Theo thỏa thuận hợp tác");

    List<ContractStorageService.CertificateDeliverable> deliverables = new ArrayList<>();
    List<Map<String, Object>> deliverableRows = db.queryForList("""
        select d.id, d.content_type, d.due_at, d.status, d.acceptance_checklist,
               cr.platform,
               s.revision as approved_revision,
               s.url as draft_url,
               u.file_name as draft_file_name,
               rev.created_at as approved_at,
               pub.url as post_url,
               pub.created_at as published_at
        from collaboration_deliverable d
        join creator cr on cr.id = d.creator_id
        left join lateral (
          select r.submission_revision, r.created_at
          from collaboration_content_review r
          where r.deliverable_id = d.id and r.decision = 'APPROVE'
          order by r.submission_revision desc limit 1
        ) rev on true
        left join collaboration_submission s
          on s.deliverable_id = d.id and s.revision = rev.submission_revision
        left join collaboration_video_upload u on u.id = s.video_upload_id
        left join lateral (
          select p.url, p.created_at
          from collaboration_publication p
          where p.deliverable_id = d.id
            and (rev.submission_revision is null or p.submission_revision = rev.submission_revision)
          order by p.submission_revision desc limit 1
        ) pub on true
        where d.collaboration_id = ?
        order by d.due_at, d.id
        """, collaboration);

    int totalChecklistCount = 0;
    for (var item : deliverableRows) {
      deliverables.add(new ContractStorageService.CertificateDeliverable(
          String.valueOf(item.get("content_type")),
          formatVnDateTime(item.get("due_at")),
          translateDeliverableStatus(String.valueOf(item.get("status")))
      ));
      if (item.get("acceptance_checklist") != null) {
        try {
          JsonNode chk = mapper.readTree(String.valueOf(item.get("acceptance_checklist")));
          if (chk.isArray()) totalChecklistCount += chk.size();
        } catch (Exception ignored) {}
      }
    }

    String acceptedAt = "—";
    String acceptedBy = brandName;
    String metricSourceLabel = "—";
    String actualResultText = "Chưa ghi nhận kết quả";
    String financialEvidenceRef = "Chưa có mã tham chiếu";
    String financialEvidenceUrl = null;
    Map<String, String> postEvidenceByDeliverable = new HashMap<>();

    for (var outcome : db.queryForList("""
        select a.accepted_at, r.revision as outcome_revision, r.source, r.payload::text as payload_json,
               r.calculation::text as calc_json,
               coalesce(nullif(trim(u.full_name),''), u.email) as actor_name
        from collaboration_outcome_acceptance a
        join collaboration_outcome_revision r on r.collaboration_id=a.collaboration_id and r.revision=a.outcome_revision
        left join "user" u on u.id=a.actor_id
        where a.collaboration_id=? and a.reopened_at is null
        order by a.accepted_at desc limit 1
        """, collaboration)) {
      acceptedAt = formatVnDateTime(outcome.get("accepted_at"));
      if (outcome.get("actor_name") != null) acceptedBy = String.valueOf(outcome.get("actor_name"));
      metricSourceLabel = translateOutcomeSource(String.valueOf(outcome.get("source")));
      String revLabel = "Bản kết quả #" + outcome.get("outcome_revision");
      financialEvidenceRef = revLabel + " · Đã nghiệm thu";

      try {
        JsonNode payload = outcome.get("payload_json") != null ? mapper.readTree(String.valueOf(outcome.get("payload_json"))) : null;
        JsonNode calc = outcome.get("calc_json") != null ? mapper.readTree(String.valueOf(outcome.get("calc_json"))) : null;

        if (payload != null) {
          if (payload.hasNonNull("financialEvidence") && !payload.get("financialEvidence").asText().isBlank()) {
            financialEvidenceUrl = payload.get("financialEvidence").asText().trim();
          }
          if (payload.has("posts") && payload.get("posts").isArray()) {
            for (JsonNode pNode : payload.get("posts")) {
              String dId = pNode.path("deliverableId").asText("");
              String evUrl = pNode.path("evidenceUrl").asText("").trim();
              if (!dId.isBlank() && !evUrl.isBlank()) {
                postEvidenceByDeliverable.put(dId, evUrl);
              }
            }
          }
        }

        List<String> metricsSummary = new ArrayList<>();
        NumberFormat vnNum = NumberFormat.getNumberInstance(Locale.forLanguageTag("vi-VN"));
        if (calc != null) {
          if (calc.hasNonNull("views")) metricsSummary.add(vnNum.format(calc.get("views").asLong()) + " lượt xem");
          if (calc.hasNonNull("likes") && calc.hasNonNull("comments") && calc.hasNonNull("shares")) {
            long eng = calc.get("likes").asLong() + calc.get("comments").asLong() + calc.get("shares").asLong();
            metricsSummary.add(vnNum.format(eng) + " tương tác");
          }
          if (calc.hasNonNull("clicks")) metricsSummary.add(vnNum.format(calc.get("clicks").asLong()) + " lượt nhấp");
          if (calc.hasNonNull("actualCost")) metricsSummary.add("Chi phí thực tế: " + formatVnd(calc.get("actualCost").asLong(), c.get("currency")));
        }
        if (!metricsSummary.isEmpty()) {
          actualResultText = String.join(" · ", metricsSummary);
        }
      } catch (Exception ignored) {}
    }

    String kpiType = c.get("committed_kpi_type") != null ? String.valueOf(c.get("committed_kpi_type")) : null;
    Number kpiTarget = c.get("committed_kpi_target") instanceof Number n ? n : null;
    String kpiTargetText = c.get("committed_kpis") != null && !KpiMetrics.read(c).isEmpty()
        ? KpiMetrics.describe(c) : (kpiType != null && kpiTarget != null)
        ? translateKpiType(kpiType) + " ≥ " + NumberFormat.getNumberInstance(Locale.forLanguageTag("vi-VN")).format(kpiTarget.longValue())
        : "Không cam kết KPI (nghiệm thu theo tiêu chí nội dung)";

    String acceptanceCriteriaText = totalChecklistCount > 0
        ? "Đạt đủ " + totalChecklistCount + " tiêu chí kiểm duyệt nội dung & phê duyệt bản nháp"
        : "Đã phê duyệt bản nháp và xác nhận kết quả bàn giao";

    String paymentStatusText = translatePaymentStatus(
        c.get("payment_status") != null ? String.valueOf(c.get("payment_status")) : "PENDING")
        + " (Thanh toán trực tiếp ngoài hệ thống, độc lập với nghiệm thu)";

    List<ContractStorageService.CertificateArtifact> artifacts = new ArrayList<>();
    for (var item : deliverableRows) {
      String dId = String.valueOf(item.get("id"));
      String draftName = item.get("draft_file_name") != null
          ? String.valueOf(item.get("draft_file_name"))
          : (item.get("draft_url") != null ? "Liên kết bản nháp" : "Bản nháp đã duyệt");
      String revText = item.get("approved_revision") != null
          ? "Bản nháp #" + item.get("approved_revision")
          : "Đã duyệt";
      artifacts.add(new ContractStorageService.CertificateArtifact(
          String.valueOf(item.get("content_type")),
          item.get("platform") != null ? String.valueOf(item.get("platform")) : "—",
          item.get("post_url") != null ? String.valueOf(item.get("post_url")) : null,
          formatVnDateTime(item.get("published_at")),
          draftName,
          revText,
          formatVnDateTime(item.get("approved_at")),
          postEvidenceByDeliverable.get(dId)
      ));
    }

    String feeText = formatVnd(c.get("agreed_fee"), c.get("currency"));
    var pdf = storage.renderAcceptanceCertificate(new ContractStorageService.CertificateData(
        collaboration.toString().substring(0, 8).toUpperCase(Locale.ROOT),
        campaignName,
        brandName,
        creatorDisplay,
        channelLabels.isEmpty() ? "—" : String.join(", ", channelLabels),
        feeText,
        contractSummary,
        formatVnDateTime(c.get("completed_at")),
        deliverables,
        acceptedAt,
        acceptedBy,
        metricSourceLabel,
        kpiTargetText,
        actualResultText,
        acceptanceCriteriaText,
        paymentStatusText,
        financialEvidenceRef,
        financialEvidenceUrl,
        artifacts
    ));
    var file=storage.store(pdf);
    UUID id=UUID.randomUUID();
    db.update("insert into acceptance_certificate(id,collaboration_id,contract_id,file_key,sha256) values(?,?,?,?,?)",
        id,collaboration,contract.map(r->r.get("id")).orElse(null),file.key().toString(),file.sha256());
    audit.record("CERTIFICATE_ISSUED","ACCEPTANCE_CERTIFICATE",id,null,Map.of("sha256",file.sha256()),null);
    return pdf;
  }

  private static String formatVnDateTime(Object raw) {
    if (raw == null) return "—";
    Instant instant = null;
    if (raw instanceof Timestamp ts) instant = ts.toInstant();
    else if (raw instanceof java.time.OffsetDateTime odt) instant = odt.toInstant();
    else if (raw instanceof Instant inst) instant = inst;
    if (instant != null) {
      return DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
          .withZone(ZoneId.of("Asia/Ho_Chi_Minh"))
          .format(instant);
    }
    return String.valueOf(raw);
  }

  private static String formatVnd(Object fee, Object currency) {
    if (fee == null) return "—";
    long val = fee instanceof BigDecimal bd ? bd.longValue() : ((Number) fee).longValue();
    String cur = currency == null ? "VND" : String.valueOf(currency);
    return NumberFormat.getNumberInstance(Locale.forLanguageTag("vi-VN")).format(val) + " " + cur;
  }

  private static String translateVerificationLevel(String level) {
    return switch (level) {
      case "PROVIDER_VERIFIED" -> "Hợp đồng điện tử (Đã ký hai bên)";
      case "HAND_SIGNED_UPLOAD", "MANUAL_SIGNED" -> "Hợp đồng ký tay (Đã xác nhận hai bên)";
      default -> "Hợp đồng đã xác thực";
    };
  }

  private static String translateDeliverableStatus(String status) {
    return switch (status) {
      case "APPROVED" -> "Đã duyệt";
      case "SUBMITTED" -> "Đã nộp";
      case "PENDING" -> "Đang thực hiện";
      default -> status;
    };
  }

  private static String translateOutcomeSource(String source) {
    return switch (source) {
      case "SELF_REPORTED" -> "Nhà sáng tạo khai báo";
      case "BRAND_REPORTED" -> "Thương hiệu ghi nhận";
      case "PUBLIC_POST_CRAWL" -> "Thu thập tự động từ bài đăng";
      default -> source;
    };
  }

  private static String translateKpiType(String kpiType) {
    return switch (kpiType) {
      case "VIEWS" -> "Lượt xem";
      case "CLICKS" -> "Lượt nhấp";
      case "LIKES" -> "Lượt thích";
      case "COMMENTS" -> "Bình luận";
      case "SHARES" -> "Chia sẻ";
      default -> kpiType;
    };
  }

  private static String translatePaymentStatus(String status) {
    return switch (status) {
      case "PAID" -> "Đã thanh toán";
      case "BRAND_REPORTED" -> "Thương hiệu đã báo chuyển khoản";
      case "DISPUTED" -> "Đang đối soát khiếu nại";
      default -> "Chờ thanh toán";
    };
  }

  private List<Map<String,Object>> creator(UUID collaboration) {
    return db.queryForList("""
        select u.id,u.email from collaboration c join creator_master m on m.id=c.master_id
        join "user" u on u.id=m.user_id where c.id=? and m.status='ACTIVE' and u.status='ACTIVE'
        and u.role='CREATOR' and u.email_verified
        and exists(select 1 from collaboration_channel where collaboration_id=c.id)
        and not exists(select 1 from collaboration_channel ch join creator cr on cr.id=ch.creator_id
          where ch.collaboration_id=c.id and cr.master_id is distinct from m.id)
        """,collaboration);
  }
  private boolean unclaimed(UUID collaboration) {
    return Boolean.TRUE.equals(db.queryForObject("""
        select c.master_id is null and not exists(select 1 from collaboration_channel ch
        join creator cr on cr.id=ch.creator_id where ch.collaboration_id=c.id and cr.master_id is not null)
        from collaboration c where c.id=?
        """,Boolean.class,collaboration));
  }

  @Transactional(rollbackFor=Exception.class)
  public Summary invite(UUID collaboration,UUID id,long version,String method,String email) throws IOException {
    var row=locked(collaboration,id,version);
    if (!"DRAFT".equals(row.get("status"))) throw conflict("Draft required");
    boolean guest="GUEST_LINK_OTP".equals(method);
    String source;
    if (guest) {
      if (!unclaimed(collaboration) || email==null || email.isBlank()) throw conflict("Unclaimed channel and email required");
      source="BRAND_PROVIDED_UNVERIFIED";
    } else {
      var owner=creator(collaboration);
      if (!"PORTAL_OTP".equals(method) || owner.size()!=1 || email!=null) throw conflict("Verified Creator required");
      email=(String)owner.getFirst().get("email");
      source="CREATOR_PORTAL";
    }
    if (guest) {
      var file=storage.store(storage.appendEvidence(new ContractStorageService.StoredPdf(
          UUID.fromString((String)row.get("draft_key")),(String)row.get("draft_sha256")),
          List.of("Email do Thương hiệu cung cấp. OTP chỉ xác thực quyền truy cập email.")));
      db.update("update collaboration_contract set document_version=document_version+1,draft_key=?,draft_sha256=? where id=?",
          file.key().toString(),file.sha256(),id);
    }
    db.update("update collaboration_contract set signing_method=?,creator_contact=?,contact_source=?,status='PENDING_BRAND',state_version=state_version+1 where id=?",
        method,email,source,id);
    audit.record("CONTRACT_SENT","CONTRACT",id,null,method,null);
    return summary(effective(collaboration).orElseThrow());
  }

  private Map<String,Object> lockContract(UUID id) {
    var rows=db.queryForList("""
        select k.* from collaboration c join collaboration_contract k on k.collaboration_id=c.id
        where k.id=? for update of c,k
        """,id);
    if(rows.isEmpty()) throw new ForbiddenException("Contract unavailable");
    return rows.getFirst();
  }
  private ContractSigningProvider.Challenge challenge(Map<String,Object> row,boolean guest) {
    UUID collaboration=(UUID)row.get("collaboration_id");
    boolean brand="PENDING_BRAND".equals(row.get("status"));
    String contact;
    if (brand && !guest) {
      own(collaboration);
      contact=db.queryForObject("select email from \"user\" where id=? and status='ACTIVE' and email_verified",String.class,Permissions.actor().getId());
    } else {
      if (!"PENDING_CREATOR".equals(row.get("status"))) throw conflict("Creator signature is not pending");
      contact=(String)row.get("creator_contact");
      if (guest) {
        if (!"GUEST_LINK_OTP".equals(row.get("signing_method")) || !unclaimed(collaboration)) throw conflict("Guest unavailable");
      } else {
        var owner=creator(collaboration);
        if (!"PORTAL_OTP".equals(row.get("signing_method")) || owner.size()!=1 ||
            !Permissions.actor().getId().equals(owner.getFirst().get("id")) || !contact.equals(owner.getFirst().get("email")))
          throw new ForbiddenException("Verified Creator required");
      }
    }
    return new ContractSigningProvider.Challenge((UUID)row.get("id"),((Number)row.get("document_version")).intValue(),
        (String)row.get("draft_sha256"),brand?"BRAND":"CREATOR",contact);
  }

  @Transactional
  public void portalCode(UUID id) {
    var row=lockContract(id);
    var c=challenge(row,false);
    otp.send(c,"BRAND".equals(c.partyRole())?"BRAND_PORTAL":"CREATOR_PORTAL");
  }

  @Transactional(rollbackFor=Exception.class)
  public boolean portalSign(UUID id,long version,String code) throws IOException {
    var row=lockContract(id);
    stateVersion(row,version);
    var c=challenge(row,false);
    if (!otp.verify(c,code)) return false;
    sign(row,c,false);
    return true;
  }

  private void stateVersion(Map<String,Object> row,long version) {
    if (((Number)row.get("state_version")).longValue()!=version) throw conflict("Contract has changed");
  }

  private void sign(Map<String,Object> row,ContractSigningProvider.Challenge c,boolean guest) throws IOException {
    int n=db.update("""
        update contract_party_signature set signed_at=now() where contract_id=? and version=? and party_role=?
        and signer_contact=? and draft_sha256=? and used_at is not null and signed_at is null
        """,c.contractId(),c.version(),c.partyRole(),c.signerContact(),c.draftSha256());
    if(n!=1) throw conflict("Verified signature required");
    if ("BRAND".equals(c.partyRole())) {
      db.update("update collaboration_contract set status='PENDING_CREATOR',state_version=state_version+1 where id=?",c.contractId());
      if ("GUEST_LINK_OTP".equals(row.get("signing_method"))) {
        String token=token(row,"INVITATION",10080);
        mail.requireConfigured();
        mail.sendContractLink((String)row.get("creator_contact"),frontend+"/contracts/sign#token="+token);
      }
    } else {
      var lines=new ArrayList<String>();
      lines.add("SHA-256: "+c.draftSha256());
      for (var signature:db.queryForList("select * from contract_party_signature where contract_id=? and version=? and signed_at is not null order by signed_at",c.contractId(),c.version()))
        lines.add(signature.get("party_role")+" · "+signature.get("signer_contact")+" · "+signature.get("contact_source")+" · "+signature.get("signed_at"));
      var finalFile=storage.store(storage.appendEvidence(new ContractStorageService.StoredPdf(UUID.fromString((String)row.get("draft_key")),c.draftSha256()),lines));
      db.update("update collaboration_contract set status='SIGNED',verification_level='OTP_CONFIRMED',final_key=?,final_sha256=?,state_version=state_version+1 where id=?",
          finalFile.key().toString(),finalFile.sha256(),c.contractId());
      db.update("update contract_guest_token set revoked_at=now() where contract_id=? and revoked_at is null",c.contractId());
    }
    audit.recordAs(guest?null:Permissions.actor().getId(),"CONTRACT_PARTY_SIGNED","CONTRACT",c.contractId(),null,
        Map.of("party",c.partyRole(),"source",guest?"BRAND_PROVIDED_UNVERIFIED":"PORTAL","sha256",c.draftSha256()),null);
  }

  private String token(Map<String,Object> row,String purpose,int minutes) {
    byte[] bytes=new byte[32];
    new java.security.SecureRandom().nextBytes(bytes);
    String value=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    db.update("insert into contract_guest_token(token_hash,contract_id,version,purpose,expires_at) values(?,?,?,?,now()+? * interval '1 minute')",
        tokenHash(value),row.get("id"),row.get("document_version"),purpose,minutes);
    return value;
  }
  private String tokenHash(String value) {
    return ContractStorageService.hash(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
  }

  private Map<String,Object> guest(String value,String purpose) {
    var ids=db.queryForList("select contract_id from contract_guest_token where token_hash=? and purpose=?",UUID.class,tokenHash(value),purpose);
    if(ids.isEmpty()) throw new ForbiddenException("Guest link unavailable");
    var row=lockContract(ids.getFirst());
    var valid=db.queryForList("select token_hash from contract_guest_token where token_hash=? and version=? and expires_at>now() and revoked_at is null for update",
        tokenHash(value),row.get("document_version"));
    if(valid.isEmpty()) throw new ForbiddenException("Guest link unavailable");
    challenge(row,true);
    return row;
  }

  @Transactional
  public Map<String,Object> preview(String value) {
    var row=guest(value,"INVITATION");
    var names=db.queryForMap("""
        select p.name as campaign,b.business_name as brand from collaboration c join campaign p on p.id=c.campaign_id
        join brand_profile b on b.id=p.brand_profile_id where c.id=?
        """,row.get("collaboration_id"));
    String email=(String)row.get("creator_contact");
    names.put("contact",email.substring(0,1)+"***"+email.substring(email.lastIndexOf('@')));
    names.put("status",row.get("status"));
    names.put("expectedVersion",row.get("state_version"));
    return names;
  }
  @Transactional
  public void guestCode(String value) {
    var row=guest(value,"INVITATION");
    otp.send(challenge(row,true),"BRAND_PROVIDED_UNVERIFIED");
  }
  @Transactional
  public String verifyGuest(String value,String code) {
    var row=guest(value,"INVITATION");
    if (!otp.verify(challenge(row,true),code)) return null;
    db.update("update contract_guest_token set revoked_at=now() where contract_id=? and purpose='VERIFIED_SESSION' and revoked_at is null",row.get("id"));
    return token(row,"VERIFIED_SESSION",10);
  }
  @Transactional
  public byte[] guestFile(String value) {
    var row=guest(value,"VERIFIED_SESSION");
    return storage.read(new ContractStorageService.StoredPdf(UUID.fromString((String)row.get("draft_key")),(String)row.get("draft_sha256")));
  }
  @Transactional(rollbackFor=Exception.class)
  public void guestSign(String value,long version,String key) throws IOException {
    if (key==null || key.isBlank() || key.length()>100) throw new ValidationException("Invalid Idempotency-Key");
    var tokens=db.queryForList("select contract_id from contract_guest_token where token_hash=? and purpose='VERIFIED_SESSION'",UUID.class,tokenHash(value));
    if (tokens.isEmpty()) throw new ForbiddenException("Guest session unavailable");
    lockContract(tokens.getFirst());
    var receipt=db.queryForList("select sign_expected_version from contract_guest_token where token_hash=? and sign_key_hash=? and expires_at>now()", Long.class,tokenHash(value),tokenHash(key));
    if (!receipt.isEmpty()) {
      if (receipt.getFirst()!=version) throw conflict("Idempotency key reused for different input");
      return;
    }
    var row=guest(value,"VERIFIED_SESSION");
    stateVersion(row,version);
    sign(row,challenge(row,true),true);
    db.update("update contract_guest_token set sign_key_hash=?,sign_expected_version=? where token_hash=?",tokenHash(key),version,tokenHash(value));
  }

  private static BusinessException conflict(String message) {
    return new BusinessException(ErrorCode.DEAL_STATE_CONFLICT,message);
  }
}
