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
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;

class CollaborationExecutionUnitTest {
  final JdbcTemplate db = mock(JdbcTemplate.class);
  final ObjectMapper json = new ObjectMapper();
  final DealStore store = new DealStore(db, json, Clock.fixed(Instant.parse("2026-12-13T12:00:00Z"), ZoneOffset.UTC));
  final DealService deals = mock(DealService.class);
  final AuditService audit = mock(AuditService.class);
  final ExecutionHistoryReader history = mock(ExecutionHistoryReader.class);
  final CollaborationExecution service = new CollaborationExecution(store, deals,
      mock(ExecutionSnapshot.class), audit, history, mock(CollaborationVideo.class));
  final UUID id = UUID.randomUUID(), unitId = UUID.randomUUID();
  final Map<String, Object> collaboration = new HashMap<>();
  final Map<String, Object> unit = new HashMap<>();

  @BeforeEach void setup() {
    var brand = TestActors.user(Role.BRAND);
    TestActors.authenticate(brand);
    collaboration.putAll(Map.of("id", id, "campaign_id", UUID.randomUUID(), "brand_user_id", brand.getId(),
        "status", "IN_PROGRESS", "campaign_status", "ACTIVE", "execution_revision", 4L));
    unit.putAll(Map.of("id", unitId, "revision", 2L, "submission_revision", 1L, "status", "SUBMITTED",
        "acceptance_checklist", "[\"Logo\",\"Disclosure\"]", "revision_rounds", 0, "max_revision_rounds", 1));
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
  @AfterEach void clear() { SecurityContextHolder.clearContext(); }
  void noWrites() {
    assertThat(mockingDetails(db).getInvocations()).noneMatch(i -> i.getMethod().getName().equals("update"));
    verifyNoInteractions(audit);
    verify(deals, never()).remembered(anyString(), anyString(), any(), any());
  }
  void successfulView() {
    when(history.snapshot(id)).thenReturn(Map.of("id", id, "status", "IN_PROGRESS"));
    when(deals.remembered(anyString(), anyString(), any(), any())).thenAnswer(i -> i.getArgument(3));
  }

  @ParameterizedTest
  @ValueSource(strings = {"duplicate", "missing", "extra"})
  void approvalRequiresExactlyTheNegotiatedChecklist(String selection) {
    var checklist = switch (selection) {
      case "duplicate" -> List.of("Logo", "Logo", "Disclosure");
      case "missing" -> List.of("Logo");
      default -> List.of("Logo", "Disclosure", "Unnegotiated");
    };
    assertThatThrownBy(() -> service.decide(id, unitId,
        new ExecutionDtos.Decision(2, 1, "APPROVE", checklist, null), "approve"))
        .isInstanceOf(ValidationException.class);
    noWrites();
  }

  @Test void contentApprovalWritesReviewAndAdvancesDeliverableWithoutUsingRevisionRound() {
    successfulView();
    var request = new ExecutionDtos.Decision(2, 1, "APPROVE", List.of("Disclosure", "Logo"), null);
    var result = service.decide(id, unitId, request, "approve");
    assertThat(result.path("id").asText()).isEqualTo(id.toString());
    verify(db).update(startsWith("insert into collaboration_content_review"), any(UUID.class), eq(unitId),
        eq(1L), eq("APPROVE"), eq("[\"Disclosure\",\"Logo\"]"), isNull(), any(UUID.class), eq(store.time()));
    verify(db).update(startsWith("update collaboration_deliverable"), eq("APPROVED"), eq(0), eq(unitId));
    verify(audit).record(eq("CONTENT_APPROVED"), eq("COLLABORATION"), eq(id), isNull(),
        argThat(data -> data instanceof Map<?, ?> m && unitId.equals(m.get("deliverableId"))), isNull());
    verify(deals).remembered(eq("content-review:" + unitId), eq("approve"), eq(request), eq(result));
  }

  @Test void revisionLimitPreventsFurtherChangeRequest() {
    unit.put("revision_rounds", 1);
    assertThatThrownBy(() -> service.decide(id, unitId,
        new ExecutionDtos.Decision(2, 1, "REQUEST_CHANGES", List.of(), "Please edit"), "changes"))
        .isInstanceOfSatisfying(BusinessException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.DEAL_STATE_CONFLICT))
        .hasMessageContaining("revision limit");
    noWrites();
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "\t"})
  void decide_UTCID08_changeRequestRequiresNonblankReason(String reason) {
    assertThatThrownBy(() -> service.decide(id, unitId,
        new ExecutionDtos.Decision(2, 1, "REQUEST_CHANGES", List.of(), reason), "blank-reason"))
        .isInstanceOf(ValidationException.class);
    noWrites();
    assertThat(unit.get("revision_rounds")).isEqualTo(0);
    assertThat(unit.get("status")).isEqualTo("SUBMITTED");
  }

  @Test void reviewExecution_UTCID06_returnsSavedResponseWithoutAnotherReview() {
    var request = new ExecutionDtos.FinalReview(4, 1, 5, 4, true, "Good work", List.of());
    var saved = json.createObjectNode().put("id", id.toString()).put("status", "COMPLETED");
    when(deals.replay("execution-final-review:" + id, "saved-review", request)).thenReturn(saved);
    assertThat(service.review(id, request, "saved-review")).isSameAs(saved);
    noWrites();
    verifyNoInteractions(history);
  }

  @Test void staleSubmissionRevisionCannotReviewNewerContent() {
    assertThatThrownBy(() -> service.decide(id, unitId,
        new ExecutionDtos.Decision(2, 2, "APPROVE", List.of("Logo", "Disclosure"), null), "stale"))
        .isInstanceOf(BusinessException.class).hasMessageContaining("revision changed");
    noWrites();
  }

  @Test void acceptRequiresRecordedOutcomeBeforeAnyAcceptanceWrite() {
    assertThatThrownBy(() -> service.accept(id, new ExecutionDtos.Accept(4, 1), "accept"))
        .isInstanceOf(BusinessException.class).hasMessageContaining("Record an outcome");
    noWrites();
  }

  @Test void finalReviewRequiresAcceptedOutcomeBeforePersistingRating() {
    assertThatThrownBy(() -> service.review(id,
        new ExecutionDtos.FinalReview(4, 1, 5, 4, true, "Good work", List.of()), "review"))
        .isInstanceOf(BusinessException.class).hasMessageContaining("Accept outcome");
    noWrites();
  }

  @Test void otherBrandCannotApproveContent() {
    TestActors.authenticate(TestActors.user(Role.BRAND));
    assertThatThrownBy(() -> service.decide(id, unitId,
        new ExecutionDtos.Decision(2, 1, "APPROVE", List.of("Logo", "Disclosure"), null), "foreign"))
        .isInstanceOf(ForbiddenException.class);
    noWrites();
  }

  @Test
  void brandReportsOffPlatformPaymentAfterAcceptance() {
    collaboration.put("status", "COMPLETED");
    collaboration.put("payment_status", "PENDING");
    when(history.snapshot(id)).thenAnswer(inv -> Map.of(
        "id", id, "status", collaboration.get("status"), "paymentStatus", "BRAND_REPORTED"));
    when(deals.remembered(anyString(), anyString(), any(), any())).thenAnswer(inv -> inv.getArgument(3));

    var res = service.reportPayment(id, new ExecutionDtos.PaymentReport("FT123", "Transferred"), "pay-rep-1");

    assertThat(res.path("paymentStatus").asText()).isEqualTo("BRAND_REPORTED");
    verify(db).update(startsWith("update collaboration set payment_status='BRAND_REPORTED'"), any(), eq(id));
    verify(audit).record(eq("PAYMENT_BRAND_REPORTED"), eq("COLLABORATION"), eq(id), isNull(), any(), isNull());
  }

  @Test
  void brandCannotReportPaymentWhileInProgress() {
    collaboration.put("status", "IN_PROGRESS");
    collaboration.put("payment_status", "PENDING");

    assertThatThrownBy(() -> service.reportPayment(id, new ExecutionDtos.PaymentReport("FT123", null), "pay-rep-2"))
        .isInstanceOf(BusinessException.class);
    noWrites();
  }

  @Test
  void creatorConfirmsOrDisputesReportedPayment() {
    var creator = TestActors.user(Role.CREATOR);
    TestActors.authenticate(creator);
    UUID masterId = UUID.randomUUID();
    collaboration.put("status", "COMPLETED");
    collaboration.put("payment_status", "BRAND_REPORTED");
    collaboration.put("master_id", masterId);
    when(deals.canAccessCollaboration(creator.getId(), id)).thenReturn(true);
    when(deals.remembered(anyString(), anyString(), any(), any())).thenAnswer(inv -> inv.getArgument(3));
    when(history.snapshot(id)).thenAnswer(inv -> Map.of(
        "id", id, "status", "COMPLETED", "paymentStatus", collaboration.get("payment_status")));

    assertThatThrownBy(() -> service.confirmPayment(id, new ExecutionDtos.PaymentConfirmation(false, " "), "pay-cfm-0"))
        .isInstanceOf(ValidationException.class);

    when(db.update(startsWith("update collaboration set payment_status=?"), any(Object[].class)))
        .thenAnswer(inv -> {
          collaboration.put("payment_status", inv.getArgument(1));
          return 1;
        });

    var paid = service.confirmPayment(id, new ExecutionDtos.PaymentConfirmation(true, "OK"), "pay-cfm-1");
    assertThat(paid.path("paymentStatus").asText()).isEqualTo("PAID");
  }
}
