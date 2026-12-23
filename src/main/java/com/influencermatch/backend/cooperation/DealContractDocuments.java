package com.influencermatch.backend.cooperation;

import static com.influencermatch.backend.cooperation.DealStore.*;

import com.influencermatch.backend.contract.ContractStorageService;
import com.influencermatch.backend.contract.ContractWord;
import com.influencermatch.backend.exception.ValidationException;
import java.io.IOException;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class DealContractDocuments {
  private final DealStore store;
  private final ContractStorageService pdf;
  private final CollaborationVideoStorage storage;
  private final ContractWord word;

  record HistoryFile(UUID id, int revision, String type, java.time.Instant createdAt) {}

  record Status(UUID draftId, UUID brandSignedId, UUID bothSignedId, boolean wordAvailable,
      String extraTerms, boolean sent, List<HistoryFile> history) {}

  record DocumentFile(byte[] bytes, boolean word) {}

  Optional<Map<String, Object>> latest(UUID deal, UUID proposal, String type, UUID parent) {
    return store.optional("""
        select * from deal_contract_document
        where deal_id=? and proposal_id=? and document_type=? and parent_id is not distinct from cast(? as uuid)
        order by sequence_no desc limit 1
        """, deal, proposal, type, parent);
  }

  Status status(UUID deal, UUID proposal, boolean brand) {
    var draft = latest(deal, proposal, "DRAFT", null).orElse(null);
    if (draft == null) return new Status(null, null, null, false, "", false, brand ? history(deal) : List.of());
    UUID draftId = uuid(draft.get("id"));
    var signed = latest(deal, proposal, "BRAND_SIGNED", draftId).orElse(null);
    UUID brandId = signed == null ? null : uuid(signed.get("id"));
    boolean sent = store.optional("select document_id from deal_contract_delivery where document_id=?", brandId).isPresent();
    if (!brand && !sent) return new Status(null, null, null, false, "", false, List.of());
    UUID both = brandId == null ? null : latest(deal, proposal, "BOTH_SIGNED", brandId)
        .map(row -> uuid(row.get("id"))).orElse(null);
    return new Status(brand ? draftId : null, brandId, both, brand && draft.get("word_key") != null,
        brand ? (String) draft.get("extra_terms") : "", sent, brand ? history(deal) : List.of());
  }

  private List<HistoryFile> history(UUID deal) {
    return store.db.query("""
        select f.id,p.revision,f.document_type,f.created_at from deal_contract_document f
        join cooperation_proposal p on p.id=f.proposal_id where f.deal_id=?
        order by f.sequence_no desc limit 50
        """, (row, index) -> new HistoryFile(row.getObject("id", UUID.class), row.getInt("revision"),
            row.getString("document_type"), row.getTimestamp("created_at").toInstant()), deal);
  }

  UUID draft(UUID deal, Map<String, Object> proposal, UUID actor, String extra, byte[] upload, boolean docx)
      throws IOException {
    if (upload != null && !docx) return save(deal, proposal, actor, "DRAFT", null, extra, upload, null);
    if (upload != null) return save(deal, proposal, actor, "DRAFT", null, extra, word.pdf(upload), upload);
    var names = store.one("""
        select c.name, b.business_name from cooperation_deal d join campaign c on c.id=d.campaign_id
        join brand_profile b on b.id=c.brand_profile_id where d.id=?
        """, deal);
    var channels = new LinkedHashMap<String, String>();
    for (var member : store.db.queryForList("""
        select c.id, c.platform, coalesce(c.display_name,c.user_name) as display_name, c.user_name as username from cooperation_member m
        join creator c on c.id=m.creator_id where m.deal_id=? order by c.id
        """, deal)) {
      channels.put(member.get("id").toString(), "%s · %s (@%s)".formatted(
          member.get("platform"), member.get("display_name"), member.get("username")));
    }
    var lines = new ArrayList<String>();
    lines.add("Bản đề xuất " + proposal.get("revision"));
    lines.add("Thương hiệu: " + names.get("business_name"));
    lines.add("Nhà sáng tạo: " + String.join(" / ", channels.values()));
    lines.add("Chiến dịch: " + names.get("name"));
    lines.add("Phí hợp tác: " + proposal.get("fee") + " " + proposal.get("currency"));
    if (proposal.get("kpis") != null && !KpiMetrics.read(proposal).isEmpty()) lines.add("KPI: " + KpiMetrics.describe(proposal));
    else if (proposal.get("kpi_type") != null) lines.add("KPI: " + proposal.get("kpi_type") + " " + proposal.get("kpi_target"));
    for (var item : store.decode(proposal.get("deliverables"))) {
      lines.add(channels.get(item.path("creatorId").asText()) + " · " + item.path("quantity").asText()
          + " × " + item.path("contentType").asText() + " · Hạn: " + item.path("dueAt").asText()
          + " · Số vòng sửa: " + item.path("maxRevisionRounds").asText());
      item.path("acceptanceChecklist").forEach(check -> lines.add(check.asText()));
    }
    lines.add("Điều khoản: " + Objects.toString(proposal.get("terms"), ""));
    if (!extra.isBlank()) lines.add(extra);
    lines.add("Thương hiệu ký và ghi rõ họ tên: ____________________");
    lines.add("");
    lines.add("Nhà sáng tạo ký và ghi rõ họ tên: ____________________");
    var wordLines = new ArrayList<>(lines);
    wordLines.addFirst("HỢP ĐỒNG HỢP TÁC");
    return save(deal, proposal, actor, "DRAFT", null, extra, pdf.render("Hợp đồng hợp tác", lines), word.render(wordLines));
  }

  UUID save(UUID deal, Map<String, Object> proposal, UUID actor, String type, UUID parent,
      String extra, byte[] bytes, byte[] editable) {
    var stored = pdf.store(bytes);
    UUID wordKey = editable == null ? null : storage.storeContractWord(editable);
    UUID id = UUID.randomUUID();
    store.db.update("""
        insert into deal_contract_document(id,deal_id,proposal_id,document_type,parent_id,pdf_key,pdf_sha256,
          word_key,word_sha256,extra_terms,uploaded_by) values(?,?,?,?,?,?,?,?,?,?,?)
        """, id, deal, proposal.get("id"), type, parent, stored.key(), stored.sha256(), wordKey,
        editable == null ? null : ContractStorageService.hash(editable), extra, actor);
    return id;
  }

  DocumentFile file(UUID deal, UUID id, boolean editable) {
    var row = store.optional("select * from deal_contract_document where deal_id=? and id=?", deal, id)
        .orElseThrow(() -> new com.influencermatch.backend.exception.NotFoundException("Contract file not found"));
    if (!editable) return new DocumentFile(pdf.read(new ContractStorageService.StoredPdf(
        uuid(row.get("pdf_key")), (String) row.get("pdf_sha256"))), false);
    if (row.get("word_key") == null) throw conflict("Bản hiện tại chỉ có PDF.");
    byte[] bytes = storage.readContractWord(uuid(row.get("word_key")));
    if (!ContractStorageService.hash(bytes).equals(row.get("word_sha256"))) throw new IllegalStateException("Document integrity check failed");
    return new DocumentFile(bytes, true);
  }

  void deliver(UUID signed, UUID invitation) {
    store.db.update("insert into deal_contract_delivery(document_id, invitation_id) values(?,?) on conflict(document_id) do update set invitation_id=excluded.invitation_id",
        signed, invitation);
  }

  boolean live(UUID signed) {
    return store.optional("""
        select d.document_id from deal_contract_delivery d left join cooperation_invitation i on i.id=d.invitation_id
        where d.document_id=? and (d.invitation_id is null or (i.status='PENDING' and i.expires_at>?))
        """, signed, store.time()).isPresent();
  }

  void complete(UUID deal, UUID collaboration, Map<String, Object> proposal, UUID signed) {
    var file = store.one("select pdf_key,pdf_sha256 from deal_contract_document where id=? and deal_id=?", signed, deal);
    var original = store.one("""
        select brand.pdf_key,brand.pdf_sha256 from deal_contract_document final_scan
        join deal_contract_document brand on brand.id=final_scan.parent_id where final_scan.id=?
        """, signed);
    var terms = new LinkedHashMap<String,Object>();
    for (String field : List.of("revision", "fee", "currency", "terms", "kpi_type", "kpi_target")) terms.put(field, proposal.get(field));
    if (proposal.get("kpis") != null) terms.put("kpis", store.decode(proposal.get("kpis")));
    terms.put("deliverables", store.decode(proposal.get("deliverables")));
    store.db.update("""
        insert into collaboration_contract(id,collaboration_id,proposal_id,proposal_revision,locked_terms,
          status,signing_method,verification_level,draft_key,draft_sha256,final_key,final_sha256)
        values(?,?,?,?,?::jsonb,'SIGNED','HAND_SIGNED','HAND_SIGNED_UPLOAD',?,?,?,?)
        """, UUID.randomUUID(), collaboration, proposal.get("id"), proposal.get("revision"), store.encode(terms),
        original.get("pdf_key").toString(), original.get("pdf_sha256"), file.get("pdf_key").toString(), file.get("pdf_sha256"));
    store.db.update("update collaboration set contract_policy='DOCUMENT_REQUIRED' where id=?", collaboration);
  }

  boolean verifyFinalEvidence(UUID collaborationId, Map<String, Object> contractRow) {
    if (!"SIGNED".equals(contractRow.get("status"))
        || !"HAND_SIGNED_UPLOAD".equals(contractRow.get("verification_level"))) {
      return false;
    }
    String draftKey = Objects.toString(contractRow.get("draft_key"), "");
    String draftSha = Objects.toString(contractRow.get("draft_sha256"), "");
    String finalKey = Objects.toString(contractRow.get("final_key"), "");
    String finalSha = Objects.toString(contractRow.get("final_sha256"), "");
    if (draftKey.isBlank() || draftSha.length() != 64 || finalKey.isBlank() || finalSha.length() != 64) {
      return false;
    }
    if (!collaborationId.equals(contractRow.get("collaboration_id"))) {
      return false;
    }
    try {
      byte[] stored = pdf.read(new ContractStorageService.StoredPdf(UUID.fromString(finalKey), finalSha));
      return stored != null && stored.length > 0;
    } catch (RuntimeException ex) {
      return false;
    }
  }
}
