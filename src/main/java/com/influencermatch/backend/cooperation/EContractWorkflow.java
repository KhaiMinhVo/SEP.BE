package com.influencermatch.backend.cooperation;

import static com.influencermatch.backend.cooperation.DealStore.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.influencermatch.backend.contract.ContractStorageService;
import com.influencermatch.backend.exception.*;
import com.influencermatch.backend.notification.enums.NotificationType;
import com.influencermatch.backend.notification.service.NotificationService;
import com.influencermatch.backend.security.permission.*;
import com.influencermatch.backend.user.enums.Role;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
class EContractWorkflow {
  private static final Set<String> EDITABLE = Set.of("PREPARING", "DRAFT", "FAILED", "VOIDED");
  private static final List<String> BRAND = List.of("client_name", "client_address", "client_tax_code",
      "client_rep", "client_rep_title", "sign_place");
  private static final List<String> CREATOR = List.of("contractor_name", "contractor_birth_date", "contractor_id_no",
      "contractor_id_issue", "contractor_address", "contractor_bank_account", "contractor_tax_code");
  private final DealStore store;
  private final EContractOtp otp;
  private final DealService deals;
  private final EContractClient client;
  private final ContractStorageService files;
  private final NotificationService notifications;
  @Value("${ECONTRACT_WEBHOOK_SECRET:}") private String webhookSecret;

  @Value("${CREATOR_INVITATION_FRONTEND_BASE_URL:https://www.influencermatch.site}") private String frontend;

  @Value("${ECONTRACT_REDIRECT_ENABLED:true}") private boolean redirectEnabled;

  record Status(long revision, boolean editable, boolean prepareReady, boolean released,
      boolean brandSigned, boolean creatorSigned, boolean finalReady, String state, Map<String,String> fields, String email,
      UUID attemptId, List<String> missingParties, boolean draftNeedsRefresh,
      boolean otpRequired, boolean brandOtpVerified, boolean creatorOtpVerified,
      @com.fasterxml.jackson.annotation.JsonUnwrapped EContractOtp.View otp) {}

  private record Context(Map<String,Object> deal, Map<String,Object> contract, Map<String,Object> attempt, boolean brand) {}

  private Context access(UUID collaboration, boolean lock, boolean brandOnly) {
    if (store.optional("select collaboration_id from cooperation_econtract where collaboration_id=?", collaboration).isEmpty()) {
      throw new NotFoundException("Electronic contract not found");
    }
    var deal = store.one("select * from cooperation_deal where collaboration_id=?" + (lock ? " for update" : ""), collaboration);
    boolean brand = Permissions.actor().getRole() == Role.BRAND;
    if (brand) {
      deals.readOwned(uuid(deal.get("campaign_id")), uuid(deal.get("id")));
      Permissions.require(Permission.MANAGE_OWN_COLLABORATION);
    } else {
      if (brandOnly) throw new ForbiddenException("Brand required");
      deals.portalAccess(deal);
      if (!deals.actor().equals(deal.get("accepted_by"))) throw new ForbiddenException("Creator who confirmed the offer required");
    }
    var contract = row(collaboration, lock);
    if (lock) {
      deal = store.one("select * from cooperation_deal where collaboration_id=?", collaboration);
      if (!"CONFIRMED".equals(deal.get("status"))) throw conflict("Hợp tác này đã đóng.");
    }
    return new Context(deal, contract, attempt(contract), brand);
  }

  private Map<String,Object> row(UUID collaboration, boolean lock) {
    return store.one("select * from cooperation_econtract where collaboration_id=?" + (lock ? " for update" : ""), collaboration);
  }

  private Map<String,Object> attempt(Map<String,Object> contract) {
    return contract.get("current_attempt") == null ? Map.of() : store.one(
        "select * from cooperation_econtract_attempt where id=?", contract.get("current_attempt"));
  }

  private Map<String,String> fields(Map<String,Object> contract, boolean brand) {
    Map<String,String> result = new LinkedHashMap<>();
    store.decode(contract.get(brand ? "brand_fields" : "creator_fields")).fields()
        .forEachRemaining(field -> result.put(field.getKey(), field.getValue().asText()));
    if (Set.of("SUBMITTING","SIGNING","COMPLETED","DECLINED").contains(
        Objects.toString(attempt(contract).get("state"), ""))) return result;
    var deal = store.one("select brand_user_id, accepted_by from cooperation_deal where collaboration_id=?",contract.get("collaboration_id"));
    result.putAll(profile(uuid(deal.get(brand ? "brand_user_id" : "accepted_by"))));
    return result;
  }

  private Map<String,String> profile(UUID user) {
    Map<String,String> fields = new LinkedHashMap<>();
    store.decode(store.one("select contract_profile from \"user\" where id=?",user).get("contract_profile"))
        .fields().forEachRemaining(e -> fields.put(e.getKey(),e.getValue().asText()));
    return fields;
  }

  public Map<String,String> ownProfile() {
    boolean brand = Permissions.actor().getRole() == Role.BRAND;
    if (!brand && Permissions.actor().getRole() != Role.CREATOR) throw new ForbiddenException("Tài khoản không hỗ trợ hợp đồng.");
    return profile(deals.actor());
  }

  public Map<String,String> saveOwnProfile(Map<String,String> input) {
    ownProfile();
    var clean = com.influencermatch.backend.user.service.ContractProfileFields.validate(
        Permissions.actor().getRole(),input);
    store.db.update("update \"user\" set contract_profile=?::jsonb where id=?",store.encode(clean),deals.actor());
    return clean;
  }

  private String email(UUID id) {
    return (String)store.one("select email from \"user\" where id=? and status='ACTIVE' and email_verified", id).get("email");
  }

  private boolean complete(Map<String,String> fields, List<String> required) {
    return required.stream().allMatch(key -> fields.containsKey(key) && !fields.get(key).isBlank());
  }

  private Status status(Context context) {
    var a = context.attempt();
    var c = context.contract();
    String state = Objects.toString(a.get("state"), "WAITING_DETAILS");
    var data = store.decode(a.get("provider_data"));
    UUID user = uuid(context.deal().get(context.brand() ? "brand_user_id" : "accepted_by"));
    String email = email(user);
    var ownFields = fields(c, context.brand());
    if (!context.brand() && "SIGNING".equals(state)) ownFields.putAll(profile(user));
    if (ownFields.isEmpty()) {
      if (context.brand()) {
        var names = store.one("""
            select b.business_name,u.full_name from campaign c join brand_profile b on b.id=c.brand_profile_id
            join "user" u on u.id=? where c.id=?
            """, user, context.deal().get("campaign_id"));
        ownFields.put("client_name", Objects.toString(names.get("business_name"), ""));
        ownFields.put("client_rep", Objects.toString(names.get("full_name"), ""));
      } else ownFields.put("contractor_name", Permissions.actor().getFullName());
    }
    boolean finalReady = state.equals("COMPLETED") && store.optional("""
        select id from collaboration_contract where collaboration_id=? and proposal_id=? and signing_method='ECONTRACT'
          and final_key is not null order by created_at desc limit 1
        """, c.get("collaboration_id"),c.get("proposal_id")).isPresent();
    var missing = new ArrayList<String>(2);
    if (!complete(fields(c,true), BRAND)) missing.add("BRAND");
    if (!complete(fields(c,false), CREATOR)) missing.add("CREATOR");
    boolean editable = "CONFIRMED".equals(context.deal().get("status")) && (a.isEmpty() || EDITABLE.contains(state));
    boolean stale = editable && "DRAFT".equals(state) && missing.isEmpty()
        && !currentDraft(context,uuid(c.get("collaboration_id")));
    boolean required = EContractOtp.required(a);
    boolean brandVerified = otp.verified(a,true), creatorVerified = otp.verified(a,false);
    boolean needsCode = required && "SIGNING".equals(state) && (context.brand()
        ? data.path("brandSigned").asBoolean() && !brandVerified
        : brandVerified && Boolean.TRUE.equals(a.get("released")) && data.path("creatorSigned").asBoolean() && !creatorVerified);
    return new Status(((Number)c.get("revision")).longValue(), editable, missing.isEmpty(),
        Boolean.TRUE.equals(a.get("released")), data.path("brandSigned").asBoolean(), data.path("creatorSigned").asBoolean(), finalReady,
        state, ownFields, email, uuid(a.get("id")), List.copyOf(missing), stale, required, brandVerified, creatorVerified,
        needsCode ? otp.view(a,data,context.brand()) : null);
  }

  @Transactional(readOnly=true)
  public Optional<Status> detail(UUID id) {
    var c = access(id,false,false);
    if (c.contract().isEmpty()) return Optional.empty();
    return Optional.of(status(c));
  }

  @Transactional
  public Status update(UUID id, long revision, Map<String,String> input) {
    var c = access(id,true,false);
    var current = status(c);
    if (!current.editable() || current.revision()!=revision) throw conflict("Hợp đồng đã thay đổi. Vui lòng tải lại.");
    var keys = c.brand() ? BRAND : CREATOR;
    if (!keys.containsAll(input.keySet()) || input.values().stream().anyMatch(v -> v == null || v.length()>500))
      throw new ValidationException("Thông tin không hợp lệ hoặc thuộc về bên còn lại.");
    Map<String,String> clean = new LinkedHashMap<>();
    input.forEach((key,value) -> clean.put(key, value.trim()));
    if (!c.brand() && clean.containsKey("contractor_birth_date") && !clean.get("contractor_birth_date").isEmpty()) {
      try { if (!LocalDate.parse(clean.get("contractor_birth_date")).isBefore(LocalDate.now(store.clock))) throw new IllegalArgumentException(); }
      catch (RuntimeException failure) { throw new ValidationException("Ngày sinh không hợp lệ."); }
    }
    var previous = fields(c.contract(), c.brand());
    saveOwnProfile(clean);
    if (previous.equals(clean)) return current;
    if (!c.attempt().isEmpty()) store.db.update(
        "update cooperation_econtract_attempt set state='SUPERSEDED' where id=?", c.attempt().get("id"));
    store.db.update("update cooperation_econtract set " + (c.brand() ? "brand_fields" : "creator_fields")
        + "=?::jsonb,revision=revision+1,current_attempt=null where collaboration_id=?", store.encode(clean), id);
    return status(access(id,false,false));
  }

  @Transactional
  public void prepare(UUID id,long revision) {
    var c = access(id,true,true);
    var current = status(c);
    if (current.revision()!=revision || !current.editable() || !current.prepareReady())
      throw conflict("Hãy tải lại và bổ sung đủ thông tin của hai bên.");
    if (Set.of("PREPARING","DRAFT").contains(current.state()) && currentDraft(c,id)) return;
    if (Set.of("PREPARING","DRAFT").contains(current.state()))
      store.db.update("update cooperation_econtract_attempt set state='SUPERSEDED' where id=?",current.attemptId());
    UUID attemptId = UUID.randomUUID();
    var proposal = store.one("select * from cooperation_proposal where id=?", c.contract().get("proposal_id"));
    var brandFields = fields(c.contract(),true);
    var creatorFields = fields(c.contract(),false);
    var values = templateValues(c, proposal, id);
    UUID brand = uuid(c.deal().get("brand_user_id")), creator = uuid(c.deal().get("accepted_by"));
    var payload = new LinkedHashMap<String,Object>(Map.of("title", "Hợp đồng hợp tác " + id,
        "templateId", client.template(), "templateLang", "vi", "templateValues", values,
        "signingOrderType", "sequential", "delivery", "link", "submit", false,
        "externalRef", attemptId.toString(), "signers", List.of(
            signer(brand, values.get("client_rep"), 1), signer(creator, values.get("contractor_name"), 2))));
    if (redirectEnabled) payload.put("redirectUrl",frontend.replaceAll("/+$","") + "/contracts/return/" + attemptId);
    store.db.update("""
        insert into cooperation_econtract_attempt(id,collaboration_id,revision,state,provider_data)
        values(?,?,?,'PREPARING',?::jsonb)
        """, attemptId, id, revision, store.encode(Map.of("payload", payload, "createdBy", brand, "creator", creator)));
    store.db.update("""
        update cooperation_econtract set current_attempt=?, brand_fields=?::jsonb, creator_fields=?::jsonb
        where collaboration_id=?
        """,attemptId,store.encode(brandFields),store.encode(creatorFields),id);
  }

  private boolean currentDraft(Context c, UUID id) {
    var proposal = store.one("select * from cooperation_proposal where id=?",c.contract().get("proposal_id"));
    var values = templateValues(c, proposal, id);
    UUID brand = uuid(c.deal().get("brand_user_id")), creator = uuid(c.deal().get("accepted_by"));
    var payload = store.decode(c.attempt().get("provider_data")).path("payload");
    return client.template().equals(payload.path("templateId").asText())
        && "vi".equals(payload.path("templateLang").asText())
        && store.json.valueToTree(values).equals(payload.path("templateValues"))
        && store.json.valueToTree(List.of(
            signer(brand, values.get("client_rep"), 1),
            signer(creator, values.get("contractor_name"), 2)))
            .equals(payload.path("signers"));
  }

  private Map<String,Object> signer(UUID id, String name, int order) {
    return Map.of("externalId", id.toString(), "email", email(id), "name", name, "signOrder", order, "signerType", "external");
  }

  Map<String,String> templateValues(Context c, Map<String,Object> proposal, UUID id) {
    ZoneId vn = ZoneId.of("Asia/Ho_Chi_Minh");
    var vnDate = java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy").withZone(vn);
    var vnDateTime = java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(vn);
    var values = fields(c.contract(), true);
    values.putAll(fields(c.contract(), false));
    if (values.containsKey("contractor_birth_date") && !values.get("contractor_birth_date").isBlank()) {
      try { values.put("contractor_birth_date", LocalDate.parse(values.get("contractor_birth_date")).format(vnDate)); }
      catch (RuntimeException ignored) {}
    }
    values.put("contract_no", id.toString());
    LocalDate todayVn = LocalDate.now(store.clock.withZone(vn));
    values.put("sign_date", todayVn.format(vnDate));
    values.put("client_phone", email(uuid(c.deal().get("brand_user_id"))));
    values.put("contractor_phone", email(uuid(c.deal().get("accepted_by"))));
    var campaign = store.one("select name,start_date,end_date from campaign where id=?", c.deal().get("campaign_id"));
    values.put("services", campaign.get("name") + "\n" + Objects.toString(proposal.get("terms"), "")
        + (proposal.get("kpis") != null && !KpiMetrics.read(proposal).isEmpty()
            ? "\nChỉ tiêu KPI mục tiêu trên tổng các ấn phẩm (theo dõi hiệu suất, không mặc định bảo đảm kết quả): " + KpiMetrics.describe(proposal)
            : proposal.get("kpi_type")==null ? "" : "\nChỉ tiêu KPI mục tiêu (kỳ vọng tham khảo để theo dõi hiệu suất, không mặc định bảo đảm kết quả): " + kpiLabel(String.valueOf(proposal.get("kpi_type"))) + " >= " + formatVndNumber(proposal.get("kpi_target"))));
    var units = store.decode(proposal.get("deliverables"));
    var delivery = new StringJoiner("\n");
    Instant latest = Instant.MIN;
    int minRounds = Integer.MAX_VALUE;
    int maxRounds = 0;
    for (var unit : units) {
      var channel = store.one("select platform,user_name from creator where id=?", UUID.fromString(unit.path("creatorId").asText()));
      Instant due = Instant.parse(unit.path("dueAt").asText());
      if (due.isAfter(latest)) latest = due;
      int unitRounds = unit.path("maxRevisionRounds").asInt();
      minRounds = Math.min(minRounds, unitRounds);
      maxRounds = Math.max(maxRounds, unitRounds);
      delivery.add(channel.get("platform") + " @" + channel.get("user_name") + " · " + unit.path("quantity").asInt()
          + " × " + unit.path("contentType").asText() + " · Hạn " + vnDateTime.format(due) + " (giờ VN)"
          + " · Số vòng sửa: " + unitRounds
          + " · Nghiệm thu: " + String.join(", ", store.json.convertValue(unit.path("acceptanceChecklist"), String[].class)));
    }
    values.put("deliverables", delivery.toString());
    LocalDate startLocal = parseLocalDate(campaign.get("start_date"));
    LocalDate campaignEnd = parseLocalDate(campaign.get("end_date"));
    LocalDate deliverableEnd = latest.equals(Instant.MIN) ? null : latest.atZone(vn).toLocalDate();
    LocalDate effectiveEnd = campaignEnd != null ? campaignEnd : deliverableEnd;
    if (startLocal != null && effectiveEnd != null && effectiveEnd.isBefore(startLocal)) {
      throw new ValidationException("Ngày kết thúc chiến dịch không được trước ngày bắt đầu.");
    }
    values.put("start_date", startLocal != null ? startLocal.format(vnDate) : "");
    values.put("end_date", effectiveEnd != null ? effectiveEnd.format(vnDate) : "");
    values.put("revision_rounds", (units.size() > 1 && minRounds != maxRounds)
        ? "Theo số vòng chỉnh sửa được quy định riêng tại từng hạng mục bàn giao."
        : String.valueOf(maxRounds));
    java.math.BigDecimal fee = new java.math.BigDecimal(proposal.get("fee").toString()).stripTrailingZeros();
    if (fee.scale() > 0) {
      throw new ValidationException("Phí hợp tác phải là số nguyên VNĐ.");
    }
    long feeWhole = fee.longValueExact();
    values.put("fee_amount", formatVndNumber(feeWhole) + " VNĐ");
    values.put("fee_in_words", vietnameseAmountInWords(feeWhole));
    values.put("fee_basis", "trọn gói cho toàn bộ công việc");
    values.put("payment_terms", "Bên A thanh toán trực tiếp cho Bên B bằng chuyển khoản vào tài khoản ngân hàng nêu tại hợp đồng trong vòng 07 ngày làm việc kể từ khi nghiệm thu và nhận đủ chứng từ hợp lệ theo thỏa thuận và quy định pháp luật áp dụng. InfluencerMatch không thu hộ, giữ hộ hay bảo lãnh khoản thanh toán này.");
    values.put("ip_terms", "Bên B giữ quyền sở hữu trí tuệ đối với nội dung do mình tạo ra (trong phạm vi quyền hợp pháp của Bên B). Bên A được cấp quyền sử dụng phi độc quyền trên các kênh truyền thông tự nhiên (organic) trong thời hạn 12 tháng kể từ khi thanh toán đầy đủ; không mặc định bao gồm quảng cáo trả phí, whitelisting, Spark Ads, chuyển nhượng hoặc cấp phép lại (trừ khi hai bên có thỏa thuận bổ sung bằng văn bản hoặc trong nội dung công việc đã chốt).");
    values.put("dispute_forum", "Tòa án nhân dân có thẩm quyền tại Việt Nam");
    values.put("copies", "02");
    return values;
  }

  private static LocalDate parseLocalDate(Object value) {
    if (value == null) return null;
    if (value instanceof java.sql.Date sqlDate) return sqlDate.toLocalDate();
    if (value instanceof LocalDate ld) return ld;
    String raw = value.toString().trim();
    return raw.isEmpty() ? null : LocalDate.parse(raw);
  }

  private static String kpiLabel(String type) {
    return switch (type) {
      case "VIEWS" -> "Lượt xem";
      case "CLICKS" -> "Lượt nhấp";
      case "LIKES" -> "Lượt thích";
      case "COMMENTS" -> "Bình luận";
      case "SHARES" -> "Lượt chia sẻ";
      default -> type;
    };
  }

  private static String formatVndNumber(Object value) {
    if (value == null) return "0";
    long amount = new java.math.BigDecimal(value.toString()).longValue();
    var symbols = new java.text.DecimalFormatSymbols(Locale.GERMAN);
    return new java.text.DecimalFormat("#,##0", symbols).format(amount);
  }

  private static String vietnameseAmountInWords(long amount) {
    if (amount <= 0) return "Không đồng";
    String[] digits = {"không", "một", "hai", "ba", "bốn", "năm", "sáu", "bảy", "tám", "chín"};
    String[] scales = {"", " nghìn", " triệu", " tỷ", " nghìn tỷ"};
    var parts = new ArrayList<String>();
    int scaleIdx = 0;
    long n = amount;
    while (n > 0 && scaleIdx < scales.length) {
      int block = (int) (n % 1000);
      n /= 1000;
      if (block > 0) {
        StringBuilder sb = new StringBuilder();
        int h = block / 100, t = (block % 100) / 10, u = block % 10;
        if (h > 0 || n > 0) {
          sb.append(digits[h]).append(" trăm");
          if (t == 0 && u > 0) sb.append(" linh");
        }
        if (t > 1) {
          sb.append(sb.length() > 0 ? " " : "").append(digits[t]).append(" mươi");
          if (u == 1) sb.append(" mốt");
          else if (u == 5) sb.append(" lăm");
          else if (u > 0) sb.append(" ").append(digits[u]);
        } else if (t == 1) {
          sb.append(sb.length() > 0 ? " " : "").append("mười");
          if (u == 5) sb.append(" lăm");
          else if (u > 0) sb.append(" ").append(digits[u]);
        } else if (u > 0) {
          sb.append(sb.length() > 0 ? " " : "").append(digits[u]);
        }
        parts.add(0, sb.toString().trim() + scales[scaleIdx]);
      }
      scaleIdx++;
    }
    String result = String.join(" ", parts).trim() + " đồng";
    return Character.toUpperCase(result.charAt(0)) + result.substring(1);
  }

  private JsonNode response(JsonNode node) {
    if (node == null) return store.json.createObjectNode();
    return node.has("data") && node.get("data").isObject() ? node.get("data") : node;
  }

  private String provider(Map<String,Object> a) { return Objects.toString(a.get("provider_id"), ""); }

  private void lockCampaign(Object campaign) {
    store.one("select id from campaign where id=? for update", campaign);
  }

  @Transactional
  public Status refresh(UUID id) {
    lockCampaign(access(id,false,false).deal().get("campaign_id"));
    var context = access(id,true,false);
    var a = context.attempt();
    if (!a.isEmpty()) {
      if (context.brand() && "PREPARING".equals(a.get("state")) && provider(a).isBlank()) {
        var data = store.decode(a.get("provider_data"));
        var payload = (com.fasterxml.jackson.databind.node.ObjectNode) data.path("payload").deepCopy();
        // Pending drafts may predate the redirect allowlist setting. Keep the original idempotency key.
        if (!redirectEnabled) payload.remove("redirectUrl");
        var result = response(client.post("/contracts/send", payload, "draft-" + a.get("id")));
        String remote = result.path("id").asText();
        if (remote.isBlank()) throw new BusinessException(ErrorCode.ECONTRACT_UNAVAILABLE,"eContract chưa trả mã hợp đồng.");
        store.db.update("update cooperation_econtract_attempt set provider_id=? where id=?", remote,a.get("id"));
        return status(access(id,false,false));
      }
      refreshAttempt(id,a,context.brand());
    }
    return status(access(id,false,false));
  }

  private void refreshAttempt(UUID id, Map<String,Object> a, boolean submit) {
    String state = Objects.toString(a.get("state"), "");
    String remote = provider(a);
    if (!Set.of("PREPARING","SUBMITTING","SIGNING").contains(state) || remote.isBlank()) return;
    var external = response(client.get("/contracts/{id}",remote));
    var data = (com.fasterxml.jackson.databind.node.ObjectNode)store.decode(a.get("provider_data"));
    if ("failed".equals(external.path("processingStatus").asText())) {
      move(a,"FAILED",data);
      return;
    }
    String remoteState = external.path("status").asText();
    if (Set.of("voided","expired").contains(remoteState)) {
      if ("voided".equals(remoteState) && "SIGNING".equals(state) && Boolean.TRUE.equals(a.get("released"))) {
        var person = data.path("payload").path("signers").path(1);
        var signers = signerList(client.get("/contracts/{id}/signers",remote));
        for (var signer : signers) {
          if (matches(signer,person) && "rejected".equalsIgnoreCase(signer.path("status").asText())) {
            finishDecline(id,a,store.one("select * from cooperation_deal where collaboration_id=?",id));
            return;
          }
        }
      }
      move(a,"VOIDED",data);
      return;
    }
    if (state.equals("PREPARING") && "ready".equals(external.path("processingStatus").asText()) && remoteState.equals("draft")) {
      move(a,"DRAFT",data);
      return;
    }
    if (state.equals("SUBMITTING") && submit && Set.of("draft","pending").contains(remoteState)) {
      client.post("/contracts/{id}/submit",Map.of("delivery","link","emailLanguage","vi"),"submit-" + a.get("id"),remote);
      move(a,"SIGNING",data);
      return;
    }
    if (Set.of("in_signing","completed").contains(remoteState) && !state.equals("PREPARING")) {
      var payloadSigners = data.path("payload").path("signers");
      boolean completed = remoteState.equals("completed");
      var signers = external.path("signers");
      boolean brandSigned = data.path("brandSigned").asBoolean() || signed(signers,payloadSigners.get(0));
      boolean creatorSigned = data.path("creatorSigned").asBoolean() || signed(signers,payloadSigners.get(1));
      if (!brandSigned || (completed && !creatorSigned)) {
        var listed = signerList(client.get("/contracts/{id}/signers",remote));
        brandSigned |= signed(listed,payloadSigners.get(0));
        creatorSigned |= signed(listed,payloadSigners.get(1));
      }
      data.put("brandSigned",brandSigned);
      data.put("creatorSigned",creatorSigned);
      move(a,"SIGNING",data);
      if (brandSigned && EContractOtp.required(a) && !otp.verified(a,true)) {
        otp.send(a,data,true,true);
        return;
      }
      if (brandSigned) releaseToCreator(id,a);
      if (brandSigned && creatorSigned && EContractOtp.required(a) && !otp.verified(a,false)) {
        otp.send(a,data,false,true);
        return;
      }
      if (completed && brandSigned && creatorSigned) {
        try {
          persistFinal(id,a,data);
        } catch (BusinessException unavailable) {
          if (unavailable.code() != ErrorCode.ECONTRACT_UNAVAILABLE) throw unavailable;
        }
      }
    }
  }

  private JsonNode signerList(JsonNode response) {
    if (response == null) return store.json.createArrayNode();
    var data = response.has("data") ? response.path("data") : response;
    return data.isArray() ? data : data.path("signers");
  }

  private boolean signed(JsonNode signers,JsonNode person) {
    for (var signer : signers)
      if (matches(signer,person) && "signed".equalsIgnoreCase(signer.path("status").asText())) return true;
    return false;
  }

  private boolean matches(JsonNode signer,JsonNode person) {
    String externalId = signer.path("externalId").asText(signer.path("external_id").asText());
    String email = signer.path("email").asText(signer.path("signerEmail").asText(
        signer.path("externalSigner").path("email").asText(signer.path("external_signer").path("email").asText())));
    return !email.isBlank() && (externalId.isBlank() || person.path("externalId").asText().equals(externalId))
        && person.path("email").asText().equalsIgnoreCase(email.trim());
  }

  private void move(Map<String,Object> attempt, String state, JsonNode data) {
    if (Set.of("DECLINED","VOIDED","FAILED").contains(state))
      store.db.update("update cooperation_econtract_otp set otp_hmac=null, otp_expires_at=null where attempt_id=?",attempt.get("id"));
    store.db.update("update cooperation_econtract_attempt set state=?,provider_data=?::jsonb where id=?",
        state,store.encode(data),attempt.get("id"));
  }

  private void persistFinal(UUID id, Map<String,Object> attempt, JsonNode data) {
    String remote = provider(attempt);
    byte[] finalPdf = client.pdf(remote,true);
    if (finalPdf == null) throw new BusinessException(ErrorCode.ECONTRACT_UNAVAILABLE,"eContract chưa trả PDF đã ký.");
    var audit = response(client.get("/contracts/{id}/audit-trail",remote));
    if (!ContractStorageService.hash(finalPdf).equalsIgnoreCase(audit.path("documentSha256").asText()))
      throw new BusinessException(ErrorCode.ECONTRACT_UNAVAILABLE,"Chưa xác minh được PDF đã ký từ eContract.");
    var signed = files.store(finalPdf);
    UUID proposalId = uuid(row(id,false).get("proposal_id"));
    var proposal = store.one("select * from cooperation_proposal where id=?",proposalId);
    var terms = new LinkedHashMap<String,Object>();
    for (String field : List.of("revision","fee","currency","terms","kpi_type","kpi_target")) terms.put(field,proposal.get(field));
    if (proposal.get("kpis") != null) terms.put("kpis", store.decode(proposal.get("kpis")));
    terms.put("deliverables",store.decode(proposal.get("deliverables")));
    store.db.update("""
        insert into collaboration_contract(id,collaboration_id,proposal_id,proposal_revision,locked_terms,status,
          signing_method,verification_level,draft_key,draft_sha256,final_key,final_sha256)
        values(?,?,?,?,?::jsonb,'SIGNED','ECONTRACT','PROVIDER_VERIFIED',?,?,?,?)
        """,UUID.randomUUID(),id,proposalId,proposal.get("revision"),store.encode(terms),
        attempt.get("original_pdf_key").toString(),attempt.get("preview_sha256"),signed.key().toString(),signed.sha256());
    move(attempt,"COMPLETED",data);
    if (otp.verified(attempt,true) && otp.verified(attempt,false)) {
      store.db.update("""
          insert into econtract_completion_mail(attempt_id,signer_index)
          values (?,0),(?,1) on conflict do nothing
          """,attempt.get("id"),attempt.get("id"));
    }
    store.db.update("update cooperation_econtract_attempt set audit_trail=?::jsonb where id=?",
        store.encode(audit),attempt.get("id"));
    var deal = store.one("select id,campaign_id from cooperation_deal where collaboration_id=?", id);
    deals.contractFinalized(uuid(deal.get("campaign_id")), uuid(deal.get("id")));
  }

  @Transactional
  public byte[] preview(UUID id, UUID attemptId) {
    var c = access(id,true,true);
    var a = c.attempt();
    if (!attemptId.equals(a.get("id")) || !"DRAFT".equals(a.get("state"))) throw conflict("Hãy tạo và xem bản nháp hiện tại.");
    byte[] bytes = client.pdf(provider(a),false);
    if (bytes == null) throw new BusinessException(ErrorCode.ECONTRACT_UNAVAILABLE,"eContract chưa trả bản xem trước.");
    store.db.update("update cooperation_econtract_attempt set preview_sha256=? where id=?", ContractStorageService.hash(bytes),attemptId);
    return bytes;
  }

  @Transactional
  public void begin(UUID id,long revision, UUID attemptId) {
    var deal = access(id,false,true).deal();
    store.db.queryForList("select id from \"user\" where id in (?,?) order by id for share",
        deal.get("brand_user_id"), deal.get("accepted_by"));
    var c = access(id,true,true);
    var a = c.attempt();
    if (!attemptId.equals(a.get("id")) || status(c).revision()!=revision) throw conflict("Hợp đồng đã thay đổi. Vui lòng xem lại.");
    if (Set.of("SIGNING","SUBMITTING").contains(a.get("state"))) return;
    if (!"DRAFT".equals(a.get("state")) || a.get("preview_sha256")==null)
      throw conflict("Brand cần xem bản PDF hiện tại trước khi gửi ký.");
    if (!currentDraft(c,id)) throw conflict("Thông tin hợp đồng đã thay đổi. Hãy cập nhật bản xem trước.");
    byte[] pdf = client.pdf(provider(a),false);
    if (pdf == null || !ContractStorageService.hash(pdf).equals(a.get("preview_sha256")))
      throw conflict("Bản PDF đã thay đổi. Hãy mở bản xem trước mới.");
    var signers = store.decode(a.get("provider_data")).path("payload").path("signers");
    if (!email(uuid(c.deal().get("brand_user_id"))).equalsIgnoreCase(signers.get(0).path("email").asText())
        || !email(uuid(c.deal().get("accepted_by"))).equalsIgnoreCase(signers.get(1).path("email").asText()))
      throw conflict("Email người ký đã thay đổi. Hãy hủy bản nháp và tạo lại.");
    otp.requireConfigured(a);
    var original = files.store(pdf);
    store.db.update("update cooperation_econtract_attempt set original_pdf_key=? where id=?",original.key(),attemptId);
    move(a,"SUBMITTING",store.decode(a.get("provider_data")));
  }

  @Transactional
  public Status challenge(UUID id, UUID attemptId, String code) {
    lockCampaign(access(id,false,false).deal().get("campaign_id"));
    var context = access(id,true,false);
    var a = context.attempt();
    boolean brand = context.brand();
    if (!attemptId.equals(a.get("id")) || !EContractOtp.required(a) || !"SIGNING".equals(a.get("state")))
      throw conflict("Hợp đồng không còn chờ xác thực.");
    var data = store.decode(a.get("provider_data"));
    var signer = data.path("payload").path("signers").path(brand ? 0 : 1);
    if (!deals.actor().toString().equals(signer.path("externalId").asText())
        || !data.path(brand ? "brandSigned" : "creatorSigned").asBoolean()
        || (!brand && (!otp.verified(a,true) || !Boolean.TRUE.equals(a.get("released"))))
        || otp.verified(a,brand))
      throw conflict("Không có chữ ký cần xác thực.");
    if (code == null) {
      otp.send(a,data,brand,false);
    } else if (otp.verify(a,data,brand,code) && brand) {
      releaseToCreator(id,a);
      if (data.path("creatorSigned").asBoolean()) otp.send(a,data,false,true);
    }
    // Return the current challenge on failure so the attempt counter is committed.
    return status(access(id,false,false));
  }

  private void releaseToCreator(UUID id, Map<String,Object> attempt) {
    if (EContractOtp.required(attempt) && !otp.verified(attempt,true))
      throw conflict("Thương hiệu cần xác thực OTP trước khi chuyển hợp đồng.");
    if (store.db.update("update cooperation_econtract_attempt set released=true where id=? and not released",
        attempt.get("id")) == 0) return;
    var deal = store.one("select id, accepted_by from cooperation_deal where collaboration_id=?",id);
    notifications.createAndDispatch(uuid(deal.get("accepted_by")), NotificationType.COOPERATION_CONTRACT_READY,
        "Brand đã gửi hợp đồng điện tử", "Mở lời mời hợp tác để ký hợp đồng.", "COOPERATION_DEAL", uuid(deal.get("id")));
  }

  @Transactional(readOnly=true)
  public byte[] signingPreview(UUID id) {
    var c = access(id,false,false);
    var a = c.attempt();
    if (!c.brand() && !Boolean.TRUE.equals(a.get("released"))) throw new ForbiddenException("Hợp đồng chưa được gửi.");
    if ("COMPLETED".equals(a.get("state"))) {
      var finalContract = store.one("""
          select final_key, final_sha256 from collaboration_contract
          where collaboration_id=? and proposal_id=? and signing_method='ECONTRACT' and final_key is not null
          order by created_at desc limit 1
          """,id,c.contract().get("proposal_id"));
      return files.read(new ContractStorageService.StoredPdf(
          UUID.fromString((String) finalContract.get("final_key")), (String) finalContract.get("final_sha256")));
    }
    if (!"SIGNING".equals(a.get("state")) || a.get("original_pdf_key")==null)
      throw conflict("Chưa có bản hợp đồng để xem.");
    return files.read(new ContractStorageService.StoredPdf(uuid(a.get("original_pdf_key")),a.get("preview_sha256").toString()));
  }

  @Transactional
  public Status decline(UUID id) {
    var c = access(id,false,false);
    if (c.brand()) throw new ForbiddenException("Chỉ Creator được từ chối hợp đồng.");
    lockCampaign(c.deal().get("campaign_id"));
    store.one("select id from cooperation_deal where collaboration_id=? for update", id);
    c = access(id,false,false);
    if ("DECLINED".equals(c.attempt().get("state"))) return status(c);
    if (!"CONFIRMED".equals(c.deal().get("status"))) throw conflict("Hợp tác này đã đóng.");
    var a = c.attempt();
    if (!"SIGNING".equals(a.get("state")) || !Boolean.TRUE.equals(a.get("released"))
        || store.decode(a.get("provider_data")).path("creatorSigned").asBoolean())
      throw conflict("Hợp đồng không còn chờ bạn ký.");
    var remote = response(client.get("/contracts/{id}",provider(a)));
    if ("completed".equals(remote.path("status").asText())) {
      refreshAttempt(id,a,false);
      return status(access(id,false,false));
    }
    if (!Set.of("voided","expired").contains(remote.path("status").asText()))
      client.post("/contracts/{id}/void",Map.of("reason","Creator từ chối hợp đồng"),"decline-" + a.get("id"),provider(a));
    finishDecline(id,a,c.deal());
    return status(access(id,false,false));
  }

  private void finishDecline(UUID id, Map<String,Object> attempt, Map<String,Object> deal) {
    if (store.db.update("update collaboration set status='CANCELLED',updated_at=? where id=? and status='PLANNED'",
        store.time(),id) != 1) throw conflict("Hợp tác không còn ở trạng thái chờ hợp đồng.");
    move(attempt,"DECLINED",store.decode(attempt.get("provider_data")));
    UUID dealId = uuid(deal.get("id"));
    store.db.update("update cooperation_deal set status='CANCELLED', revision=revision+1, updated_at=? where id=?",store.time(),dealId);
    store.db.update("update cooperation_member set active=false where deal_id=?",dealId);
    deals.invalidate(dealId);
    deals.stages(dealId,"CANCELLED");
    deals.record(dealId,"CONTRACT_DECLINED",store.revision(deal)+1,Map.of(),uuid(deal.get("accepted_by")));
    if (deal.get("brand_user_id") != null)
      notifications.createAndDispatch(uuid(deal.get("brand_user_id")), NotificationType.COOPERATION_CONTRACT_DECLINED,
        "Hợp đồng bị từ chối", "Creator đã từ chối ký hợp đồng.", "COOPERATION_DEAL", dealId);
  }

  @Transactional
  public Status release(UUID id) {
    var c = access(id,true,true);
    if (!"SIGNING".equals(c.attempt().get("state")) || !status(c).brandSigned())
      throw conflict("Brand cần ký trước khi gửi cho Creator.");
    releaseToCreator(id,c.attempt());
    return status(access(id,false,false));
  }

  @Transactional
  public String signingLink(UUID id) {
    var c = access(id,true,false);
    var current = status(c);
    if (!"SIGNING".equals(current.state())
        || (c.brand() ? current.brandSigned() : !current.brandSigned() || (current.otpRequired() && !current.brandOtpVerified()) || !current.released() || current.creatorSigned()))
      throw conflict("Hiện chưa đến lượt ký của bạn.");
    var expected = store.decode(c.attempt().get("provider_data")).path("payload").path("signers").get(c.brand()?0:1);
    if (!current.email().equalsIgnoreCase(expected.path("email").asText()))
      throw conflict("Email tài khoản đã thay đổi. Hãy liên hệ Brand để tạo lại hợp đồng.");
    var result = client.post("/contracts/{id}/signing-links",Map.of(),"link-" + UUID.randomUUID(),provider(c.attempt()));
    for (var link : result.path("data")) {
      if (matches(link,expected) && link.path("signingUrl").asText().startsWith("https://econtract.online/sign/"))
        return link.path("signingUrl").asText();
    }
    throw conflict("Chưa có link ký cho tài khoản này.");
  }

  @Transactional
  public Status cancel(UUID id) {
    var c = access(id,true,true);
    var a = c.attempt();
    if (a.isEmpty() || "COMPLETED".equals(a.get("state"))) throw conflict("Hợp đồng đã hoàn tất hoặc không có yêu cầu ký.");
    if (!provider(a).isBlank() && !"VOIDED".equals(a.get("state"))) {
      var external = response(client.get("/contracts/{id}",provider(a)));
      if ("completed".equals(external.path("status").asText())) throw conflict("Hai bên đã ký. Hãy tải lại hồ sơ.");
      if (!Set.of("voided","expired").contains(external.path("status").asText()))
        client.post("/contracts/{id}/void",Map.of("reason","Thay thế bản hợp đồng"),"void-" + a.get("id"),provider(a));
    }
    move(a,"VOIDED",store.decode(a.get("provider_data")));
    store.db.update("update cooperation_econtract set revision=revision+1 where collaboration_id=?",id);
    return status(access(id,false,false));
  }

  @Transactional
  public void event(byte[] body, String signature) {
    verify(body,signature);
    JsonNode event;
    try { event=store.json.readTree(body); }
    catch (java.io.IOException failure) { throw new ValidationException("Invalid webhook JSON"); }
    String eventId=event.path("id").asText();
    String remote=event.path("data").path("contract").path("id").asText(event.path("data").path("contractId").asText());
    if (eventId.isBlank() || eventId.length()>150) throw new ValidationException("Invalid event ID");
    if (remote.isBlank()) return;
    var target=store.optional("select collaboration_id from cooperation_econtract_attempt where provider_id=?",remote);
    if (target.isEmpty()) return;
    UUID id=uuid(target.get().get("collaboration_id"));
    lockCampaign(store.one("select campaign_id from cooperation_deal where collaboration_id=?", id).get("campaign_id"));
    if (!"CONFIRMED".equals(store.one("select status from cooperation_deal where collaboration_id=? for update",id).get("status"))) return;
    var a=attempt(row(id,true));
    if (!remote.equals(provider(a))) return;
    if (store.db.update("insert into cooperation_econtract_event(event_id) values(?) on conflict do nothing",eventId)==0) return;
    String eventType = event.path("event").asText();
    var signer = event.path("data").path("signer");
    if ("signer.declined".equals(eventType) && Set.of("SIGNING","VOIDED").contains(a.get("state"))
        && Boolean.TRUE.equals(a.get("released"))
        && matches(signer,store.decode(a.get("provider_data")).path("payload").path("signers").path(1))) {
      var current = response(client.get("/contracts/{id}",remote));
      if ("voided".equals(current.path("status").asText())) {
        finishDecline(id,a,store.one("select * from cooperation_deal where collaboration_id=?",id));
        return;
      }
    }
    if (Set.of("signer.completed","contract.signed").contains(eventType)
        && "signed".equalsIgnoreCase(signer.path("status").asText())
        && Set.of("SIGNING","SUBMITTING").contains(a.get("state"))) {
      var data = (com.fasterxml.jackson.databind.node.ObjectNode)store.decode(a.get("provider_data"));
      var expected = data.path("payload").path("signers");
      if (matches(signer,expected.path(0))) data.put("brandSigned",true);
      if (matches(signer,expected.path(1))) data.put("creatorSigned",true);
      move(a,Objects.toString(a.get("state")),data);
      a = attempt(row(id,false));
    }
    refreshAttempt(id,a,false);
    var latest = attempt(row(id,false));
    if (EContractOtp.required(a) && "SIGNING".equals(latest.get("state"))) {
      var progress = store.decode(latest.get("provider_data"));
      if (progress.path("brandSigned").asBoolean() && !otp.verified(a,true)
          || progress.path("creatorSigned").asBoolean() && !otp.verified(a,false)) return;
    }
    if (Set.of("contract.completed","workflow.completed").contains(eventType)
        && !"COMPLETED".equals(attempt(row(id,false)).get("state")))
      throw new BusinessException(ErrorCode.ECONTRACT_UNAVAILABLE,"Đang đồng bộ tài liệu đã ký.");
  }

  private void verify(byte[] body,String signature) {
    try {
      if (body.length>65536 || webhookSecret.isBlank() || signature==null) throw new IllegalArgumentException();
      var parts=new HashMap<String,String>();
      for (String part : signature.split(",")) {
        String[] pair=part.trim().split("=",2);
        if (pair.length==2) parts.put(pair[0],pair[1]);
      }
      String ts=parts.get("t");
      Instant sent=Instant.ofEpochSecond(Long.parseLong(ts));
      if (Duration.between(sent,store.now()).abs().compareTo(Duration.ofMinutes(5))>0) throw new IllegalArgumentException();
      var mac=Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
      mac.update((ts+".").getBytes(StandardCharsets.UTF_8));
      if (!MessageDigest.isEqual(mac.doFinal(body),HexFormat.of().parseHex(parts.get("v1")))) throw new IllegalArgumentException();
    } catch (java.security.GeneralSecurityException | RuntimeException failure) {
      throw new ForbiddenException("Invalid eContract signature");
    }
  }
}
