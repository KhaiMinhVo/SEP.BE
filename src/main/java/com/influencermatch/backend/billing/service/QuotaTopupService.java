package com.influencermatch.backend.billing.service;

import com.influencermatch.backend.billing.dto.PaymentResponse;
import com.influencermatch.backend.billing.enums.PaymentStatus;
import com.influencermatch.backend.billing.enums.SubscriptionStatus;
import com.influencermatch.backend.billing.model.Payment;
import com.influencermatch.backend.billing.model.QuotaTopupOffer;
import com.influencermatch.backend.billing.model.Subscription;
import com.influencermatch.backend.billing.repository.PaymentRepository;
import com.influencermatch.backend.billing.repository.QuotaTopupOfferRepository;
import com.influencermatch.backend.billing.repository.SubscriptionRepository;
import com.influencermatch.backend.brand.repository.BrandProfileRepository;
import com.influencermatch.backend.config.PayOsConfig;
import com.influencermatch.backend.exception.ValidationException;
import com.influencermatch.backend.security.permission.Permission;
import com.influencermatch.backend.security.permission.Permissions;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service @RequiredArgsConstructor
public class QuotaTopupService {
  private final QuotaTopupOfferRepository offers;
  private final SubscriptionRepository subscriptions;
  private final PaymentRepository payments;
  private final BrandProfileRepository brands;
  private final PayOsConfig payOsConfig;
  private final PayOsPaymentClient payOsClient;

  public record Offer(String kind, int units, BigDecimal price, boolean active) {}
  public record OfferUpdate(int units, BigDecimal price, boolean active) {}

  @Transactional(readOnly = true)
  public List<Offer> catalog(boolean admin) {
    Permissions.require(admin ? Permission.MANAGE_PLAN : Permission.MANAGE_OWN_SUBSCRIPTION);
    return offers.findAll().stream().filter(o -> admin || o.isActive())
        .map(o -> new Offer(o.getKind(), o.getUnits(), o.getPrice(), o.isActive())).toList();
  }

  @Transactional
  public Offer configure(String kind, OfferUpdate update) {
    Permissions.require(Permission.MANAGE_PLAN);
    var offer = offers.findById(kind).orElseThrow(() -> new ValidationException("Unknown quota type"));
    if (update == null || update.units() < 0 || update.units() > 1_000_000 || update.price() == null
        || update.price().signum() < 0 || update.price().scale() > 0
        || update.price().compareTo(BigDecimal.valueOf(9_999_999_999L)) > 0
        || (update.active() && (update.units() <= 0 || update.price().signum() <= 0)))
      throw new ValidationException("A sale requires positive units and a whole-VND price");
    offer.setUnits(update.units());
    offer.setPrice(update.price());
    offer.setActive(update.active());
    offers.save(offer);
    return new Offer(kind, offer.getUnits(), offer.getPrice(), offer.isActive());
  }

  @Transactional
  public PaymentResponse checkout(String kind) {
    Permissions.require(Permission.MANAGE_OWN_SUBSCRIPTION);
    var brand = brands.findByUserId(Permissions.actor().getId())
        .orElseThrow(() -> new ValidationException("Brand profile not found"));
    brands.lockForBilling(brand.getId()).orElseThrow();
    var offer = offers.findById(kind).orElseThrow(() -> new ValidationException("Unknown quota type"));
    if (!offer.isActive() || offer.getUnits() <= 0 || offer.getPrice().signum() <= 0)
      throw new ValidationException("This quota pack is not for sale");
    Subscription sub = subscriptions.findByBrandProfileIdAndStatus(brand.getId(), SubscriptionStatus.ACTIVE)
        .stream().filter(s -> !s.isRefundHold() && s.getExpirationDate().isAfter(LocalDate.now().plusDays(1))
            && s.getPurchasedPrice().signum() > 0).findFirst()
        .orElseThrow(() -> new ValidationException("An active paid plan is required"));
    if (!payOsConfig.isConfigured()) throw new ValidationException("Payment provider is unavailable");
    var pending = payments.findRecentTopupCheckouts(brand.getId(), sub.getId(), kind,
        LocalDateTime.now().minusMinutes(15), org.springframework.data.domain.PageRequest.of(0, 1));
    if (!pending.isEmpty() && pending.get(0).getGatewayPaymentUrl() != null
        && pending.get(0).getAmount().compareTo(offer.getPrice()) == 0
        && pending.get(0).getTopupUnits().equals(offer.getUnits()))
      return new PaymentResponse(pending.get(0).getGatewayPaymentUrl(), pending.get(0).getTransactionCode());
    long amount = offer.getPrice().longValueExact();
    long orderCode = System.currentTimeMillis() * 1000 + ThreadLocalRandom.current().nextLong(1000);
    String reference = Long.toString(orderCode);
    var payment = Payment.builder().brandProfile(brand).subscription(sub)
        .topupKind(kind).topupUnits(offer.getUnits()).amount(offer.getPrice())
        .currency("VND").paymentGateway("PAYOS").transactionCode(reference)
        .status(PaymentStatus.PENDING).createdAt(LocalDateTime.now()).build();
    payments.save(payment);
    String url = payOsClient.createPaymentLink(orderCode, amount,
        "IM" + String.format("%07d", orderCode % 10_000_000));
    payment.setGatewayPaymentUrl(url);
    payments.save(payment);
    return new PaymentResponse(url, reference);
  }
}
