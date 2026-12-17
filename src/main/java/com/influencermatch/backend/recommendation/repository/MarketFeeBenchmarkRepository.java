package com.influencermatch.backend.recommendation.repository;

import com.influencermatch.backend.recommendation.model.MarketFeeBenchmark;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MarketFeeBenchmarkRepository extends JpaRepository<MarketFeeBenchmark, UUID> {
  List<MarketFeeBenchmark> findByIsActiveTrue();
}
