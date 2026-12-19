package com.influencermatch.backend.support;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SupportRequestRepository extends JpaRepository<SupportRequest, UUID> {

  List<SupportRequest> findByRequesterIdOrderByCreatedAtDesc(UUID requesterId);

  Optional<SupportRequest> findByRequesterIdAndIdempotencyKey(UUID requesterId, String idempotencyKey);

  List<SupportRequest> findAllByOrderByCreatedAtDesc();
}
