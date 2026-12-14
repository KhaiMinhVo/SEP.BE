package com.influencermatch.backend.admin.service;

import com.influencermatch.backend.admin.dto.AdminAnalyticsDtos.CampaignSummary;
import com.influencermatch.backend.admin.dto.AdminAnalyticsDtos.MonthlyUserGrowth;
import com.influencermatch.backend.admin.dto.AdminAnalyticsDtos.PlanRevenue;
import com.influencermatch.backend.admin.dto.AdminAnalyticsDtos.SubscriptionSummary;
import com.influencermatch.backend.admin.dto.AdminAnalyticsDtos.UserGrowth;
import com.influencermatch.backend.billing.enums.PaymentStatus;
import com.influencermatch.backend.billing.enums.SubscriptionStatus;
import com.influencermatch.backend.billing.repository.PaymentRepository;
import com.influencermatch.backend.billing.repository.SubscriptionRepository;
import com.influencermatch.backend.campaign.enums.CampaignStatus;
import com.influencermatch.backend.campaign.repository.CampaignRepository;
import com.influencermatch.backend.security.permission.Permission;
import com.influencermatch.backend.security.permission.Permissions;
import com.influencermatch.backend.user.repository.UserRepository;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AdminAnalyticsService {
  private final SubscriptionRepository subscriptionRepository;
  private final CampaignRepository campaignRepository;
  private final UserRepository userRepository;
  private final PaymentRepository paymentRepository;

  public SubscriptionSummary subscriptionSummary() {
    Permissions.require(Permission.MANAGE_SUBSCRIPTION);
    var counts = statusCounts(subscriptionRepository.countGroupedByStatus());
    return new SubscriptionSummary(
        counts.values().stream().mapToLong(Long::longValue).sum(),
        counts.getOrDefault(SubscriptionStatus.PENDING, 0L),
        counts.getOrDefault(SubscriptionStatus.ACTIVE, 0L),
        counts.getOrDefault(SubscriptionStatus.EXPIRED, 0L),
        counts.getOrDefault(SubscriptionStatus.CANCELLED, 0L));
  }

  public CampaignSummary campaignSummary() {
    Permissions.require(Permission.VIEW_DATA_MONITORING);
    var counts = statusCounts(campaignRepository.countGroupedByStatus());
    return new CampaignSummary(
        counts.values().stream().mapToLong(Long::longValue).sum(),
        counts.getOrDefault(CampaignStatus.DRAFT, 0L),
        counts.getOrDefault(CampaignStatus.READY_FOR_DISCOVERY, 0L),
        counts.getOrDefault(CampaignStatus.ACTIVE, 0L),
        counts.getOrDefault(CampaignStatus.COMPLETED, 0L),
        counts.getOrDefault(CampaignStatus.ARCHIVED, 0L));
  }

  private java.util.Map<Object, Long> statusCounts(List<Object[]> rows) {
    var counts = new java.util.HashMap<Object, Long>();
    rows.forEach(row -> counts.put(row[0], ((Number) row[1]).longValue()));
    return counts;
  }

  public UserGrowth userGrowth(int months) {
    Permissions.require(Permission.VIEW_DATA_MONITORING);
    YearMonth currentMonth = YearMonth.now();
    YearMonth firstMonth = currentMonth.minusMonths(months - 1L);
    List<MonthlyUserGrowth> data = new ArrayList<>(months);
    var counts = new java.util.HashMap<String, Long>();
    userRepository.countMonthlyGrowth(firstMonth.atDay(1).atStartOfDay(),
        currentMonth.plusMonths(1).atDay(1).atStartOfDay())
        .forEach(row -> counts.put(row.getMonth(), row.getTotal()));

    for (int i = 0; i < months; i++) {
      YearMonth month = firstMonth.plusMonths(i);
      data.add(
          new MonthlyUserGrowth(
              month.toString(),
              counts.getOrDefault(month.toString(), 0L)));
    }

    return new UserGrowth(months, List.copyOf(data));
  }

  public List<PlanRevenue> revenueByPlan() {
    Permissions.require(Permission.MANAGE_SUBSCRIPTION);
    return paymentRepository.findRevenueByPlanAndCurrency(PaymentStatus.PAID).stream()
        .map(
            row ->
                new PlanRevenue(
                    row.getPlanId(),
                    row.getPlanName(),
                    row.getCurrency(),
                    row.getPaymentCount(),
                    row.getRevenue()))
        .toList();
  }
}
