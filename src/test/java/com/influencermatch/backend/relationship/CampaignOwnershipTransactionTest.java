package com.influencermatch.backend.relationship;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.influencermatch.backend.brand.model.BrandProfile;
import com.influencermatch.backend.campaign.model.Campaign;
import com.influencermatch.backend.campaign.repository.CampaignRepository;
import com.influencermatch.backend.exception.NotFoundException;
import com.influencermatch.backend.relationship.service.CampaignOwnershipService;
import com.influencermatch.backend.support.TestActors;
import com.influencermatch.backend.user.enums.Role;
import java.util.*;
import org.hibernate.LazyInitializationException;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.datasource.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class CampaignOwnershipTransactionTest {
  @Configuration
  @EnableTransactionManagement(proxyTargetClass = true)
  static class Config {
    @Bean CampaignRepository campaigns() { return mock(CampaignRepository.class); }
    @Bean CampaignOwnershipService ownership(CampaignRepository campaigns) {
      return new CampaignOwnershipService(campaigns);
    }
    @Bean DataSourceTransactionManager transactionManager() {
      return new DataSourceTransactionManager(new DriverManagerDataSource("jdbc:h2:mem:ownership", "sa", ""));
    }
  }

  @AfterEach void cleanup() { SecurityContextHolder.clearContext(); }

  @Test void ownershipWorksWithoutAnOuterTransactionAndEndsBeforeCrawlerDispatch() {
    try (var context = new AnnotationConfigApplicationContext(Config.class)) {
      var user = TestActors.user(Role.BRAND);
      TestActors.authenticate(user);
      var brand = new BrandProfile();
      brand.setUser(user);
      var campaign = mock(Campaign.class);
      // Emulate a lazy association: repository.findById alone ends its own session.
      when(campaign.getBrandProfile()).thenAnswer(call -> {
        if (!TransactionSynchronizationManager.isActualTransactionActive())
          throw new LazyInitializationException("No session for campaign brand");
        return brand;
      });
      var id = UUID.randomUUID();
      var repository = context.getBean(CampaignRepository.class);
      when(repository.findById(id)).thenReturn(Optional.of(campaign));
      var ownership = context.getBean(CampaignOwnershipService.class);

      assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
      assertThat(ownership.requireOwned(id)).isSameAs(campaign);
      assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();

      brand.setUser(TestActors.user(Role.BRAND));
      assertThatThrownBy(() -> ownership.requireOwned(id)).isInstanceOf(NotFoundException.class);
      assertThatThrownBy(() -> ownership.requireOwned(UUID.randomUUID())).isInstanceOf(NotFoundException.class);
    }
  }
}
