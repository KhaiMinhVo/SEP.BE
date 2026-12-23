package com.influencermatch.backend.creator.controller;

import com.influencermatch.backend.audit.service.AuditService;
import com.influencermatch.backend.common.dto.ApiResponse;
import com.influencermatch.backend.creator.repository.CreatorRepository;
import com.influencermatch.backend.exception.ConflictException;
import com.influencermatch.backend.exception.ErrorCode;
import com.influencermatch.backend.exception.NotFoundException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/data/quality/screening")
@RequiredArgsConstructor
@PreAuthorize("hasAuthority('REVIEW_CREATOR_CLASSIFICATION')")
public class CreatorScreeningController {
  private final JdbcTemplate jdbc;
  private final CreatorRepository creators;
  private final AuditService audit;

  public enum Filter { FLAGGED, HELD, BLOCKED, CLEARED, ALL }
  public enum Action { BLOCK, CLEAR }
  public record Decision(@NotNull Action action, @NotBlank @Size(max=255) String reason,
      @NotBlank String evidenceKey, @NotNull @PositiveOrZero Long revision) {}

  @GetMapping
  public ApiResponse<?> list(@RequestParam(defaultValue="FLAGGED") Filter filter,
      @RequestParam(defaultValue="") String search, @RequestParam(defaultValue="0") int page) {
    var condition = switch (filter) {
      case FLAGGED -> "state IN ('HELD','SUSPECT')";
      case ALL -> "true";
      default -> "state='" + filter.name() + "'";
    };
    var rows = jdbc.queryForList("""
        SELECT creator_id AS "creatorId", user_name AS "userName", display_name AS "displayName",
               profile_url AS "profileUrl", platform, bio, store_name AS "storeName",
               store_bio AS "storeBio", orders, sales, sample, state, reason, revision,
               evidence_key AS "evidenceKey", count(*) OVER () AS total
        FROM creator_screening_status
        WHERE strpos(lower(concat_ws(' ', user_name, display_name)), lower(?)) > 0 AND
        """ + condition + """
         ORDER BY CASE state WHEN 'HELD' THEN 0 WHEN 'SUSPECT' THEN 1 ELSE 2 END,
                  sales DESC, creator_id LIMIT 10 OFFSET ?
        """, search.strip().replaceFirst("^@", ""), Math.max(0L, page) * 10);
    return ApiResponse.ok(Map.of("items", rows, "totalElements", rows.isEmpty() ? 0 : rows.get(0).get("total")));
  }

  @PutMapping("/{id}")
  @Transactional
  public ApiResponse<?> decide(@PathVariable UUID id, @Valid @RequestBody Decision request) {
    creators.findLockedById(id).orElseThrow(() -> new NotFoundException("Không tìm thấy kênh"));
    var previous = jdbc.queryForMap(
        "SELECT state, evidence_key, revision, reason FROM creator_screening_status WHERE creator_id=?", id);
    if (!request.evidenceKey().equals(previous.get("evidence_key"))
        || request.revision() != ((Number) previous.get("revision")).longValue()) {
      throw new ConflictException(ErrorCode.DATA_QUALITY_REVIEW_CONFLICT, "Dữ liệu kênh đã thay đổi. Hãy tải lại danh sách.");
    }
    jdbc.update("""
        INSERT INTO creator_screening (creator_id, decision, evidence_key, reason, revision)
        VALUES (?, ?, ?, ?, 1)
        ON CONFLICT (creator_id) DO UPDATE SET decision=excluded.decision,
          evidence_key=excluded.evidence_key, reason=excluded.reason,
          revision=creator_screening.revision+1, decided_at=now()
        """, id, request.action().name(), request.evidenceKey(), request.reason().strip());
    audit.record("SCREENING_" + request.action(), "Creator", id, previous, request, request.reason().strip());
    return ApiResponse.ok(Map.of("creatorId", id, "action", request.action()));
  }
}
