package com.influencermatch.backend.billing.repository;

import com.influencermatch.backend.billing.model.QuotaTopupOffer;
import org.springframework.data.jpa.repository.JpaRepository;

public interface QuotaTopupOfferRepository extends JpaRepository<QuotaTopupOffer, String> {}
