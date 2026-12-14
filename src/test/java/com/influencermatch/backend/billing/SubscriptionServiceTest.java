package com.influencermatch.backend.billing;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.influencermatch.backend.audit.service.AuditService;
import com.influencermatch.backend.billing.dto.SubscriptionDTOs.SubscriptionCreateRequest;
import com.influencermatch.backend.billing.enums.*;
import com.influencermatch.backend.billing.model.*;
import com.influencermatch.backend.billing.repository.PlanRepository;
import com.influencermatch.backend.billing.repository.SubscriptionRepository;
import com.influencermatch.backend.billing.service.*;
import com.influencermatch.backend.brand.model.BrandProfile;
import com.influencermatch.backend.brand.repository.BrandProfileRepository;
import com.influencermatch.backend.exception.*;
import com.influencermatch.backend.support.TestActors;
import com.influencermatch.backend.user.enums.Role;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.security.core.context.SecurityContextHolder;

class SubscriptionServiceTest {
  final SubscriptionRepository subscriptions=mock(SubscriptionRepository.class);
  final PlanService plans=mock(PlanService.class);
  final BrandProfileRepository brands=mock(BrandProfileRepository.class);
  final AuditService audit=mock(AuditService.class);
  final PlanRepository planRepository=mock(PlanRepository.class);
  final EntityManager em=mock(EntityManager.class);
  final SubscriptionService service=new SubscriptionService(subscriptions,plans,planRepository,brands,audit,em);
  final com.influencermatch.backend.user.model.User owner=TestActors.user(Role.BRAND);
  final BrandProfile brand=BrandProfile.builder().id(UUID.randomUUID()).user(owner).build();
  final Plan plan=Plan.builder().id(UUID.randomUUID()).status(PlanStatus.ACTIVE).price(BigDecimal.ZERO).durationDays(30).build();
  @BeforeEach void login(){TestActors.authenticate(owner);}
  @AfterEach void clear(){SecurityContextHolder.clearContext();}
  SubscriptionCreateRequest request(){return SubscriptionCreateRequest.builder().brandId(brand.getId()).planId(plan.getId()).build();}
  void lookup(){when(brands.lockForBilling(brand.getId())).thenReturn(Optional.of(brand));when(plans.findPlanEntityById(plan.getId())).thenReturn(plan);}
  @Test void freePlanInitializesDatesAndZeroQuota(){
    lookup();when(subscriptions.save(any())).thenAnswer(i->i.getArgument(0));
    var result=service.subscribeBrandToPlan(request());assertThat(result.getStatus()).isEqualTo(SubscriptionStatus.ACTIVE);
    assertThat(result.getExpirationDate()).isEqualTo(result.getStartDate().plusDays(30));
    assertThat(result.getUsedCampaignQuota()).isZero();assertThat(result.getUsedRecommendationQuota()).isZero();assertThat(result.getUsedRefreshQuota()).isZero();
    verifyNoInteractions(audit);
  }
  @Test void paidPlanCannotBeActivatedDirectlyByBrand(){
    lookup();plan.setPrice(BigDecimal.ONE);
    assertThatThrownBy(()->service.subscribeBrandToPlan(request())).isInstanceOfSatisfying(BusinessException.class,
        e->assertThat(e.code()).isEqualTo(ErrorCode.PAID_PLAN_REQUIRES_PAYMENT));verifyNoInteractions(subscriptions,audit);
  }

  @Test void subscribingForForeignBrandFailsBeforePlanLookupOrWrites() {
    brand.setUser(TestActors.user(Role.BRAND));
    when(brands.lockForBilling(brand.getId())).thenReturn(Optional.of(brand));
    assertThatThrownBy(() -> service.subscribeBrandToPlan(request())).isInstanceOf(ForbiddenException.class);
    verifyNoInteractions(plans, subscriptions, audit);
  }

  @Test void adminCanActivatePaidPlanAndAuditsPurchasedTerms() {
    TestActors.authenticate(TestActors.user(Role.ADMIN));
    lookup(); plan.setPrice(new BigDecimal("200000")); plan.setPlanName("Standard");
    when(plans.toResponse(plan)).thenAnswer(i -> new PlanService(planRepository, audit).toResponse(plan));
    when(subscriptions.save(any())).thenAnswer(i -> i.getArgument(0));
    var response = service.subscribeBrandToPlan(request());
    assertThat(response.getStatus()).isEqualTo(SubscriptionStatus.ACTIVE);
    assertThat(response.getPlan().getPrice()).isEqualByComparingTo("200000");
    assertThat(response.getExpirationDate()).isEqualTo(response.getStartDate().plusDays(30));
    verify(audit).record(eq("CREATE_SUBSCRIPTION"), eq("Subscription"), any(), isNull(), any(), anyString());
    verify(subscriptions).save(any());
  }
  @Test void inactivePlanAndExistingActiveSubscriptionAreConflicts(){
    lookup();plan.setStatus(PlanStatus.INACTIVE);
    assertThatThrownBy(()->service.subscribeBrandToPlan(request())).isInstanceOf(BusinessException.class);
    verify(subscriptions,never()).save(any());plan.setStatus(PlanStatus.ACTIVE);
    when(subscriptions.existsByBrandProfileIdAndStatusAndExpirationDateGreaterThanEqual(eq(brand.getId()),eq(SubscriptionStatus.ACTIVE),eq(LocalDate.now()))).thenReturn(true);
    assertThatThrownBy(()->service.subscribeBrandToPlan(request()))
        .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.SUBSCRIPTION_CONFLICT));
    verify(subscriptions).existsByBrandProfileIdAndStatusAndExpirationDateGreaterThanEqual(
        brand.getId(), SubscriptionStatus.ACTIVE, LocalDate.now());
    verify(subscriptions,never()).save(any());verifyNoInteractions(audit);
  }
  @Test void foreignBrandCannotReadSubscriptions(){
    brand.setUser(TestActors.user(Role.BRAND));when(brands.findById(brand.getId())).thenReturn(Optional.of(brand));
    assertThatThrownBy(()->service.getSubscriptionsForBrand(brand.getId())).isInstanceOf(ForbiddenException.class);verifyNoInteractions(subscriptions,audit);
  }
  @Test void cancellationPreservesQuotaAndAdminNoopDoesNotAudit(){
    TestActors.authenticate(TestActors.user(Role.ADMIN));var sub=Subscription.builder().id(UUID.randomUUID()).brandProfile(brand).plan(plan)
        .status(SubscriptionStatus.ACTIVE).startDate(LocalDate.of(2026,1,1)).expirationDate(LocalDate.now().plusDays(30)).usedCampaignQuota(2).build();
    when(subscriptions.findById(sub.getId())).thenReturn(Optional.of(sub));when(brands.lockForBilling(brand.getId())).thenReturn(Optional.of(brand));
    service.cancelSubscription(sub.getId());service.cancelSubscription(sub.getId());
    assertThat(sub.getStatus()).isEqualTo(SubscriptionStatus.ACTIVE);assertThat(sub.isCancelAtPeriodEnd()).isTrue();assertThat(sub.getUsedCampaignQuota()).isEqualTo(2);
    assertThat(sub.getExpirationDate()).isEqualTo(LocalDate.now().plusDays(30));
    verify(audit,times(1)).record(eq("CANCEL_SUBSCRIPTION"),anyString(),eq(sub.getId()),any(),any(),anyString());
  }
  @Test
  @org.junit.jupiter.api.DisplayName("checkAndDeductCampaignQuota UTCID01/03 [N/A]: Reserves available quota and rejects exhausted quota")
  void checkAndDeductCampaignQuotaSuccessAndExceeded(){
    var activePlan = Plan.builder().id(UUID.randomUUID()).campaignQuota(2).build();
    var sub = Subscription.builder().id(UUID.randomUUID()).brandProfile(brand).plan(activePlan)
        .status(SubscriptionStatus.ACTIVE).expirationDate(LocalDate.now().plusDays(10)).usedCampaignQuota(1).build();
    when(subscriptions.findByBrandProfileId(brand.getId())).thenReturn(List.of(sub));
    when(subscriptions.reserveCampaignQuotaAtomically(eq(sub.getId()), any())).thenReturn(1, 0);
    service.checkAndDeductCampaignQuota(brand.getId());
    verify(subscriptions).reserveCampaignQuotaAtomically(eq(sub.getId()), any());
    verify(em).refresh(sub);
    verify(subscriptions, never()).save(any());

    assertThatThrownBy(() -> service.checkAndDeductCampaignQuota(brand.getId()))
        .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.QUOTA_EXCEEDED));
    verify(subscriptions, times(2)).reserveCampaignQuotaAtomically(eq(sub.getId()), any());
    verify(em, times(1)).refresh(sub);
  }

  @Test void trialPlanCanOnlyBeUsedOnceByBrand() {
    lookup();
    var pastTrial = Subscription.builder()
        .brandProfile(brand)
        .plan(Plan.builder().price(BigDecimal.ZERO).planName("FREE").build())
        .status(SubscriptionStatus.EXPIRED)
        .build();
    when(subscriptions.findByBrandProfileId(brand.getId())).thenReturn(List.of(pastTrial));

    assertThatThrownBy(() -> service.subscribeBrandToPlan(request()))
        .isInstanceOfSatisfying(BusinessException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.SUBSCRIPTION_CONFLICT));
    verify(subscriptions, never()).save(any());
  }

  @Test void checkAndDeductCampaignQuota_expiresTodaySucceeds() {
    var activePlan = Plan.builder().id(UUID.randomUUID()).campaignQuota(2).build();
    var sub = Subscription.builder().id(UUID.randomUUID()).brandProfile(brand).plan(activePlan)
        .status(SubscriptionStatus.ACTIVE).expirationDate(LocalDate.now()).usedCampaignQuota(1).build();
    when(subscriptions.findByBrandProfileId(brand.getId())).thenReturn(List.of(sub));
    when(subscriptions.reserveCampaignQuotaAtomically(eq(sub.getId()), any())).thenReturn(1);

    service.checkAndDeductCampaignQuota(brand.getId());

    verify(subscriptions).reserveCampaignQuotaAtomically(eq(sub.getId()), any());
    verify(em).refresh(sub);
  }

  @Test void checkAndDeductCampaignQuota_expiredYesterdayThrowsForbidden() {
    var activePlan = Plan.builder().id(UUID.randomUUID()).campaignQuota(2).build();
    var sub = Subscription.builder().id(UUID.randomUUID()).brandProfile(brand).plan(activePlan)
        .status(SubscriptionStatus.ACTIVE).expirationDate(LocalDate.now().minusDays(1)).usedCampaignQuota(0).build();
    when(subscriptions.findByBrandProfileId(brand.getId())).thenReturn(List.of(sub));

    assertThatThrownBy(() -> service.checkAndDeductCampaignQuota(brand.getId()))
        .isInstanceOf(ForbiddenException.class);
    verify(subscriptions, never()).reserveCampaignQuotaAtomically(any(), any());
  }

  @Test void checkAndDeductCampaignQuota_underRefundHoldThrowsForbidden() {
    var activePlan = Plan.builder().id(UUID.randomUUID()).campaignQuota(2).build();
    var sub = Subscription.builder().id(UUID.randomUUID()).brandProfile(brand).plan(activePlan)
        .status(SubscriptionStatus.ACTIVE).refundHold(true).expirationDate(LocalDate.now().plusDays(5)).usedCampaignQuota(0).build();
    when(subscriptions.findByBrandProfileId(brand.getId())).thenReturn(List.of(sub));

    assertThatThrownBy(() -> service.checkAndDeductCampaignQuota(brand.getId()))
        .isInstanceOf(ForbiddenException.class);
    verify(subscriptions, never()).reserveCampaignQuotaAtomically(any(), any());
  }
}
