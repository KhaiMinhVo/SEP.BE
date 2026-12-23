package com.influencermatch.backend.billing.model;

import jakarta.persistence.*;
import java.math.BigDecimal;
import lombok.*;

@Entity
@Table(name = "quota_topup_offer")
@Getter @Setter @NoArgsConstructor
public class QuotaTopupOffer {
  @Id @Column(length = 32)
  private String kind;
  @Column(nullable = false)
  private int units;
  @Column(nullable = false, precision = 19, scale = 2)
  private BigDecimal price;
  @Column(nullable = false)
  private boolean active;
}
