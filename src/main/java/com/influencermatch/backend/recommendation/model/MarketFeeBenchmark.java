package com.influencermatch.backend.recommendation.model;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.*;

@Entity
@Table(name = "market_fee_benchmark")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MarketFeeBenchmark {

  @Id
  @GeneratedValue(strategy = GenerationType.UUID)
  @Column
  private UUID id;

  @Column(nullable = false, length = 32)
  private String platform;

  @Column(name = "content_type", nullable = false, length = 64)
  private String contentType;

  @Column(name = "follower_min", nullable = false)
  private Long followerMin;

  @Column(name = "follower_max")
  private Long followerMax;

  @Column(name = "min_vnd", nullable = false)
  private Long minVnd;

  @Column(name = "max_vnd", nullable = false)
  private Long maxVnd;

  @Column(name = "source_name", nullable = false, length = 200)
  private String sourceName;

  @Column(name = "source_url", length = 500)
  private String sourceUrl;

  @Column(name = "updated_at", nullable = false)
  private LocalDateTime updatedAt;

  @Builder.Default
  @Column(name = "is_active", nullable = false)
  private Boolean isActive = Boolean.TRUE;

  @Builder.Default
  @Column(name = "benchmark_level", nullable = false, length = 16)
  private String benchmarkLevel = "SPECIFIC";
}
