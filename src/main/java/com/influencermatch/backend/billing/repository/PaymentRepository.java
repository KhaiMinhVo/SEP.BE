package com.influencermatch.backend.billing.repository;

import com.influencermatch.backend.billing.enums.PaymentStatus;
import com.influencermatch.backend.billing.model.Payment;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface PaymentRepository
    extends JpaRepository<Payment, UUID>, JpaSpecificationExecutor<Payment> {

  interface PlanRevenueProjection {
    UUID getPlanId();

    String getPlanName();

    String getCurrency();

    long getPaymentCount();

    BigDecimal getRevenue();
  }

  @Query("select p from Payment p where p.status = com.influencermatch.backend.billing.enums.PaymentStatus.PENDING "
      + "and p.paymentGateway = 'VNPAY' and p.gatewayCreateDate is not null "
      + "and p.createdAt < :before and (p.lastReconciledAt is null or p.lastReconciledAt < :before) "
      + "order by p.lastReconciledAt asc nulls first, p.createdAt asc")
  List<Payment> findReconciliationCandidates(@Param("before") java.time.LocalDateTime before, Pageable page);

  @Query("select p from Payment p where p.status = com.influencermatch.backend.billing.enums.PaymentStatus.PENDING "
      + "and p.paymentGateway = 'PAYOS' and p.transactionCode is not null "
      + "and p.createdAt < :before and (p.lastReconciledAt is null or p.lastReconciledAt < :before) "
      + "order by p.lastReconciledAt asc nulls first, p.createdAt asc")
  List<Payment> findPayOsReconciliationCandidates(
      @Param("before") java.time.LocalDateTime before, Pageable page);

  @Query("select p from Payment p "
      + "where p.status = com.influencermatch.backend.billing.enums.PaymentStatus.PENDING "
      + "and p.createdAt <= :expiredAt "
      + "order by p.createdAt asc")
  List<Payment> findExpiredPendingCheckouts(
      @Param("expiredAt") java.time.LocalDateTime expiredAt, Pageable page);

  @Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
  @Query("select p from Payment p where p.id = :id")
  Optional<Payment> findLockedById(@Param("id") UUID id);

  @Query("select p from Payment p where p.refundStatus = com.influencermatch.backend.billing.enums.RefundStatus.PROCESSING "
      + "and p.paymentGateway = 'VNPAY' and p.gatewayRefundRequestId is not null "
      + "and (p.gatewayRefundLastCheckedAt is null or p.gatewayRefundLastCheckedAt < :before) "
      + "order by p.gatewayRefundLastCheckedAt asc nulls first")
  List<Payment> findRefundReconciliationCandidates(@Param("before") java.time.LocalDateTime before, Pageable page);

  Optional<Payment> findByTransactionCode(String transactionCode);

  /** Find the most-recent PENDING checkout for a brand+plan created within the reuse window. */
  @Query("select p from Payment p "
      + "join p.subscription s "
      + "where p.brandProfile.id = :brandId "
      + "  and s.plan.id = :planId "
      + "  and p.status = com.influencermatch.backend.billing.enums.PaymentStatus.PENDING "
      + "  and p.topupKind is null "
      + "  and p.paymentGateway = :gateway "
      + "  and p.createdAt >= :since "
      + "order by p.createdAt desc")
  List<Payment> findRecentPendingCheckouts(
      @Param("brandId") UUID brandId,
      @Param("planId") UUID planId,
      @Param("gateway") String gateway,
      @Param("since") java.time.LocalDateTime since,
      Pageable page);

  @Query("select p from Payment p where p.brandProfile.id = :brandId and p.subscription.id = :subscriptionId "
      + "and p.topupKind = :kind and p.status = com.influencermatch.backend.billing.enums.PaymentStatus.PENDING "
      + "and p.paymentGateway = 'PAYOS' and p.createdAt >= :since order by p.createdAt desc")
  List<Payment> findRecentTopupCheckouts(
      @Param("brandId") UUID brandId, @Param("subscriptionId") UUID subscriptionId,
      @Param("kind") String kind, @Param("since") java.time.LocalDateTime since, Pageable page);

  @Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
  @Query("select p from Payment p where p.transactionCode = :code")
  Optional<Payment> findLockedByTransactionCode(@Param("code") String code);

  @EntityGraph(attributePaths = {"brandProfile", "brandProfile.user", "subscription", "subscription.plan"})
  Page<Payment> findAll(Specification<Payment> spec, Pageable pageable);

  long countByStatus(PaymentStatus status);

  @Query("select sum(p.amount) from Payment p where p.status = :status")
  BigDecimal sumAmountByStatus(@Param("status") PaymentStatus status);

  @Query(
      "select plan.id as planId, plan.planName as planName, payment.currency as currency, "
          + "count(payment.id) as paymentCount, sum(payment.amount) as revenue "
          + "from Payment payment "
          + "join payment.subscription subscription "
          + "join subscription.plan plan "
          + "where payment.status = :status "
          + "group by plan.id, plan.planName, payment.currency "
          + "order by plan.planName, payment.currency")
  List<PlanRevenueProjection> findRevenueByPlanAndCurrency(
      @Param("status") PaymentStatus status);
}
