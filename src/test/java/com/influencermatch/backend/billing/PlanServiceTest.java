package com.influencermatch.backend.billing;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.influencermatch.backend.audit.service.AuditService;
import com.influencermatch.backend.billing.dto.PlanDTOs;
import com.influencermatch.backend.billing.enums.PlanStatus;
import com.influencermatch.backend.billing.model.Plan;
import com.influencermatch.backend.billing.repository.PlanRepository;
import com.influencermatch.backend.billing.service.PlanService;
import com.influencermatch.backend.exception.*;
import com.influencermatch.backend.support.TestActors;
import com.influencermatch.backend.user.enums.Role;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.context.SecurityContextHolder;

@ExtendWith(MockitoExtension.class)
class PlanServiceTest {
  @Mock PlanRepository plans;
  @Mock AuditService audit;
  @InjectMocks PlanService service;
  final UUID id = UUID.randomUUID();

  @BeforeEach void login() { TestActors.authenticate(TestActors.user(Role.ADMIN)); }
  @AfterEach void clear() { SecurityContextHolder.clearContext(); }

  Plan existing() {
    var plan = Plan.builder().id(id).planName("Standard").price(new BigDecimal("100.00"))
        .currency("VND").durationDays(30).campaignQuota(3).recommendationQuota(5)
        .refreshQuota(2).status(PlanStatus.ACTIVE).build();
    when(plans.findById(id)).thenReturn(Optional.of(plan));
    return plan;
  }

  PlanDTOs.PlanCreateRequest createRequest(String name, BigDecimal price, int duration) {
    return PlanDTOs.PlanCreateRequest.builder().planName(name).price(price).currency("VND")
        .durationDays(duration).campaignQuota(3).recommendationQuota(5).refreshQuota(2).build();
  }

  @org.junit.jupiter.params.ParameterizedTest(name = "createPlan {0}")
  @org.junit.jupiter.params.provider.CsvSource({"UTCID01, 100000, 30", "UTCID02, 0, 1"})
  void createPersistsActivePlanAndAudits(String caseId, BigDecimal price, int duration) {
    when(plans.saveAndFlush(any())).thenAnswer(call -> {
      Plan plan = call.getArgument(0); plan.setId(id); return plan;
    });
    var request = createRequest(" Standard ", price, duration);
    var result = service.createPlan(request);
    assertThat(result.getId()).as(caseId).isEqualTo(id);
    assertThat(result.getPlanName()).isEqualTo("Standard");
    assertThat(result.getStatus()).isEqualTo(PlanStatus.ACTIVE);
    assertThat(result.getPrice()).isEqualByComparingTo(price);
    assertThat(result.getDurationDays()).isEqualTo(duration);
    assertThat(result.getCampaignQuota()).isEqualTo(3);
    assertThat(result.getCreatedAt()).isNotNull();
    verify(plans).saveAndFlush(argThat(p -> p.getPlanName().equals("Standard")
        && p.getPrice().compareTo(price) == 0 && p.getCurrency().equals("VND")));
    verify(audit).record(eq("CREATE_PLAN"), eq("Plan"), eq(id), isNull(), any(), anyString());
  }

  @Test
  @DisplayName("createPlan UTCID03 [A]: Brand cannot create plans")
  void createRequiresManagePlanPermissionBeforeAnyLookup() {
    TestActors.authenticate(TestActors.user(Role.BRAND));
    assertThatThrownBy(() -> service.createPlan(createRequest("Standard", BigDecimal.ONE, 30)))
        .isInstanceOf(ForbiddenException.class);
    verifyNoInteractions(plans, audit);
  }

  @org.junit.jupiter.params.ParameterizedTest(name = "createPlan duplicate {0}")
  @org.junit.jupiter.params.provider.CsvSource({"UTCID04, STANDARD", "UTCID05, ' Standard '"})
  void createRejectsDuplicateNormalizedPlanNameWithoutWriting(String caseId, String suppliedName) {
    when(plans.existsByPlanNameIgnoreCase(suppliedName.strip())).thenReturn(true);
    assertThatThrownBy(() -> service.createPlan(createRequest(suppliedName, BigDecimal.ONE, 30)))
        .as(caseId).isInstanceOfSatisfying(ConflictException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.RESOURCE_ALREADY_EXISTS));
    verify(plans, never()).saveAndFlush(any());
    verifyNoInteractions(audit);
  }

  @Test
  @DisplayName("getPlanById UTCID01 [N]: Brand can view an active plan")
  void brandReadsActivePlanWithoutAdminCount() {
    existing(); TestActors.authenticate(TestActors.user(Role.BRAND));
    var result = service.getPlanById(id);
    assertThat(result.getId()).isEqualTo(id);
    assertThat(result.getPlanName()).isEqualTo("Standard");
    assertThat(result.getStatus()).isEqualTo(PlanStatus.ACTIVE);
    assertThat(result.getActiveSubscriptionCount()).isNull();
    verify(plans, never()).countActiveSubscriptionsByPlan(any());
    verifyNoInteractions(audit);
  }

  @Test
  @DisplayName("getPlanById UTCID02 [N]: Admin can view an inactive plan")
  void adminReadsInactivePlanWithActiveSubscriptionCount() {
    var plan = existing(); plan.setStatus(PlanStatus.INACTIVE);
    when(plans.countActiveSubscriptionsByPlan(List.of(id)))
        .thenReturn(Collections.singletonList(new Object[] {id, 2L}));
    var result = service.getPlanById(id);
    assertThat(result.getId()).isEqualTo(id);
    assertThat(result.getStatus()).isEqualTo(PlanStatus.INACTIVE);
    assertThat(result.getActiveSubscriptionCount()).isEqualTo(2L);
    verifyNoInteractions(audit);
  }

  @Test
  @DisplayName("getPlanById UTCID03 [A]: Missing plan is not found")
  void brandCannotReadMissingPlan() {
    TestActors.authenticate(TestActors.user(Role.BRAND));
    assertThatThrownBy(() -> service.getPlanById(id)).isInstanceOf(ResourceNotFoundException.class);
    verifyNoInteractions(audit);
  }

  @Test
  @DisplayName("getPlanById UTCID04 [A]: Brand cannot read inactive plan")
  void inactivePlanIsHiddenFromBrand() {
    existing().setStatus(PlanStatus.INACTIVE);
    TestActors.authenticate(TestActors.user(Role.BRAND));
    assertThatThrownBy(() -> service.getPlanById(id)).isInstanceOf(ResourceNotFoundException.class);
    verify(plans, never()).countActiveSubscriptionsByPlan(any());
    verifyNoInteractions(audit);
  }

  @Test void updateEquivalentPriceScaleAndTrimmedNameDoesNotWriteOrAudit() {
    existing();
    var response = service.updatePlan(id, PlanDTOs.PlanUpdateRequest.builder()
        .planName(" Standard ").price(new BigDecimal("100.0")).build());
    assertThat(response.getPrice()).isEqualByComparingTo("100");
    assertThat(response.getPlanName()).isEqualTo("Standard");
    verify(plans, never()).saveAndFlush(any());
    verifyNoInteractions(audit);
  }

  @Test void updateDuplicateNamePreservesExistingEntityAndDoesNotAudit() {
    var plan = existing();
    when(plans.existsByPlanNameIgnoreCaseAndIdNot("Premium", id)).thenReturn(true);
    assertThatThrownBy(() -> service.updatePlan(id,
        PlanDTOs.PlanUpdateRequest.builder().planName(" Premium ").price(BigDecimal.ZERO).build()))
        .isInstanceOfSatisfying(ConflictException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.RESOURCE_ALREADY_EXISTS));
    assertThat(plan.getPlanName()).isEqualTo("Standard");
    assertThat(plan.getPrice()).isEqualByComparingTo("100");
    verify(plans, never()).saveAndFlush(any());
    verifyNoInteractions(audit);
  }

  @Test void updateRequiresManagePlanPermissionBeforeLookup() {
    TestActors.authenticate(TestActors.user(Role.BRAND));
    assertThatThrownBy(() -> service.updatePlan(id, PlanDTOs.PlanUpdateRequest.builder().build()))
        .isInstanceOf(ForbiddenException.class);
    verifyNoInteractions(plans, audit);
  }

  @Test void updateMissingPlanDoesNotWriteOrAudit() {
    assertThatThrownBy(() -> service.updatePlan(id, PlanDTOs.PlanUpdateRequest.builder().build()))
        .isInstanceOf(ResourceNotFoundException.class);
    verify(plans, never()).saveAndFlush(any());
    verifyNoInteractions(audit);
  }

  @Test void updateSaveFailureDoesNotEmitSuccessAudit() {
    existing();
    var failure = new org.springframework.dao.DataIntegrityViolationException("unrelated constraint");
    when(plans.saveAndFlush(any())).thenThrow(failure);
    assertThatThrownBy(() -> service.updatePlan(id,
        PlanDTOs.PlanUpdateRequest.builder().price(new BigDecimal("200")).build()))
        .isSameAs(failure);
    verifyNoInteractions(audit);
  }
}
