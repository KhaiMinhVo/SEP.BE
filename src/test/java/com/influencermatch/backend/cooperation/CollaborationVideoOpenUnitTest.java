package com.influencermatch.backend.cooperation;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencermatch.backend.audit.service.AuditService;
import com.influencermatch.backend.exception.*;
import com.influencermatch.backend.support.TestActors;
import com.influencermatch.backend.user.enums.Role;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

class CollaborationVideoOpenUnitTest {
  final JdbcTemplate db = mock(JdbcTemplate.class);
  final Instant now = Instant.parse("2026-12-14T00:00:00Z");
  final DealStore store = new DealStore(db, new ObjectMapper(), Clock.fixed(now, ZoneOffset.UTC));
  final DealService deals = mock(DealService.class);
  final UUID id = UUID.randomUUID(), unitId = UUID.randomUUID();
  final Map<String, Object> unit = new HashMap<>(Map.of("revision", 1L, "status", "PENDING"));
  CollaborationVideoStorage storage;
  CollaborationExecution service;

  @BeforeEach void setup() {
    var owner = TestActors.user(Role.CREATOR); TestActors.authenticate(owner);
    storage = new CollaborationVideoStorage(true, "https://account.r2.cloudflarestorage.com",
        "test-videos", "test-key", "test-secret");
    var video = new CollaborationVideo(store, storage, mock(TransactionTemplate.class));
    service = new CollaborationExecution(store, deals, mock(ExecutionSnapshot.class), mock(AuditService.class),
        mock(ExecutionHistoryReader.class), video);
    when(deals.canAccessCollaboration(owner.getId(), id)).thenReturn(true);
    var collaboration = Map.<String, Object>of("id", id, "campaign_id", UUID.randomUUID(),
        "brand_user_id", UUID.randomUUID(), "status", "IN_PROGRESS", "campaign_status", "ACTIVE");
    when(db.queryForList(anyString(), any(Object[].class))).thenAnswer(call -> {
      String sql = call.getArgument(0);
      if (sql.startsWith("select c.*,b.user_id")) return List.of(collaboration);
      if (sql.startsWith("select * from collaboration_deliverable")) return List.of(unit);
      if (sql.startsWith("select id from rbac_guard") || sql.startsWith("select id from \"user\"")
          || sql.startsWith("select id from campaign ") || sql.startsWith("select id from collaboration "))
        return List.of(Map.of("id", id));
      return List.of();
    });
  }
  @AfterEach void cleanup() { storage.close(); SecurityContextHolder.clearContext(); }

  @ParameterizedTest(name = "openVideo {0}: size={1}")
  @CsvSource({"UTCID01, 4096", "UTCID02, 1", "UTCID03, 100000000"})
  void validMp4CreatesSignedUploadAndPersistsDeclaredSize(String caseId, long size) {
    var result = service.openVideo(id, unitId, new ExecutionDtos.VideoUpload(1, "draft-v1.mp4", size));
    assertThat(result.url()).as(caseId).startsWith("https://account.r2.cloudflarestorage.com/");
    assertThat(result.headers()).containsEntry("content-type", "video/mp4").containsEntry("if-none-match", "*");
    assertThat(result.uploadId()).isNotNull();
    verify(db).update(startsWith("insert into collaboration_video_upload"), eq(result.uploadId()), eq(unitId),
        any(UUID.class), eq(1L), eq("draft-v1.mp4"), eq(size), eq(java.sql.Timestamp.from(now.plus(Duration.ofHours(24)))));
  }

  @ParameterizedTest(name = "openVideo UTCID04: invalid file {0}")
  @ValueSource(strings = {"video.html", "../clip.mp4", "..\\clip.mp4"})
  void invalidFileNameNeverPersistsUpload(String name) {
    assertThatThrownBy(() -> service.openVideo(id, unitId, new ExecutionDtos.VideoUpload(1, name, 4096)))
        .isInstanceOf(ValidationException.class);
    assertThat(mockingDetails(db).getInvocations()).noneMatch(i -> i.getMethod().getName().equals("update"));
  }

  @Test @DisplayName("openVideo UTCID05 [A]: Pending review cannot be replaced by another upload")
  void submittedDeliverableRejectsNewUploadWithoutWriting() {
    unit.put("status", "SUBMITTED");
    assertThatThrownBy(() -> service.openVideo(id, unitId, new ExecutionDtos.VideoUpload(1, "draft-v1.mp4", 4096)))
        .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.DEAL_STATE_CONFLICT));
    assertThat(mockingDetails(db).getInvocations()).noneMatch(i -> i.getMethod().getName().equals("update"));
  }

  @Test @DisplayName("submit multi-video: rejects duplicate uploadIds and persists ordered clips when valid")
  void multiVideoSubmissionValidatesDuplicatesAndPersistsAllClips() {
    CollaborationVideoStorage mockStorage = mock(CollaborationVideoStorage.class);
    when(mockStorage.required()).thenReturn(true);
    var videoSvc = new CollaborationVideo(store, mockStorage, mock(TransactionTemplate.class));
    var exec = new CollaborationExecution(store, deals, mock(ExecutionSnapshot.class), mock(AuditService.class),
        mock(ExecutionHistoryReader.class), videoSvc);

    unit.put("submission_revision", 0L);
    UUID u1 = UUID.randomUUID();
    UUID u2 = UUID.randomUUID();
    UUID u3 = UUID.randomUUID();

    // Duplicate uploadIds must fail fast before DB writes
    assertThatThrownBy(() -> exec.submit(id, unitId,
        new ExecutionDtos.Submission(1L, null, null, null, null, List.of(u1, u1), null), "key-dup"))
        .isInstanceOf(ValidationException.class);

    var ownerId = com.influencermatch.backend.security.permission.Permissions.actor().getId();
    var collaboration = Map.<String, Object>of("id", id, "campaign_id", UUID.randomUUID(),
        "brand_user_id", UUID.randomUUID(), "status", "IN_PROGRESS", "campaign_status", "ACTIVE");
    reset(db);
    when(db.queryForList(anyString(), any(Object[].class))).thenAnswer(call -> {
      String sql = call.getArgument(0);
      if (sql.startsWith("select c.*,b.user_id")) return List.of(collaboration);
      if (sql.startsWith("select * from collaboration_deliverable")) return List.of(unit);
      if (sql.startsWith("select * from collaboration_video_upload")) {
        UUID asked = call.getArgument(1);
        return List.of(Map.of(
            "id", asked,
            "deliverable_id", unitId,
            "actor_id", ownerId,
            "expected_revision", 1L,
            "file_name", "clip.mp4",
            "size_bytes", 2048L,
            "expires_at", java.sql.Timestamp.from(now.plusSeconds(1800))));
      }
      if (sql.startsWith("select id from collaboration_submission ")
          || sql.startsWith("select id from collaboration_submission_video ")) {
        return List.of();
      }
      if (sql.startsWith("select id from rbac_guard") || sql.startsWith("select id from \"user\"")
          || sql.startsWith("select id from campaign ") || sql.startsWith("select id from collaboration "))
        return List.of(Map.of("id", id));
      return List.of();
    });

    exec.submit(id, unitId,
        new ExecutionDtos.Submission(1L, null, null, null, u1, List.of(u1, u2, u3), null), "key-multi");

    verify(mockStorage).verify(u1, 2048L);
    verify(mockStorage).verify(u2, 2048L);
    verify(mockStorage).verify(u3, 2048L);
    verify(db).update(startsWith("insert into collaboration_submission "),
        any(UUID.class), eq(unitId), eq(1L), isNull(), eq(ownerId), eq("CREATOR_PORTAL"),
        isNull(), any(java.sql.Timestamp.class), eq(u1), isNull(), isNull());
    verify(db).update(startsWith("insert into collaboration_submission_video"),
        any(UUID.class), any(UUID.class), eq(u1), eq(0), any(java.sql.Timestamp.class));
    verify(db).update(startsWith("insert into collaboration_submission_video"),
        any(UUID.class), any(UUID.class), eq(u2), eq(1), any(java.sql.Timestamp.class));
    verify(db).update(startsWith("insert into collaboration_submission_video"),
        any(UUID.class), any(UUID.class), eq(u3), eq(2), any(java.sql.Timestamp.class));
  }
}
