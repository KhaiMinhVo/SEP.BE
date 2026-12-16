package com.influencermatch.backend.brand;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencermatch.backend.brand.dto.*;
import com.influencermatch.backend.brand.enums.Platform;
import com.influencermatch.backend.brand.model.*;
import com.influencermatch.backend.brand.repository.*;
import com.influencermatch.backend.brand.service.BrandService;
import com.influencermatch.backend.exception.*;
import com.influencermatch.backend.support.TestActors;
import com.influencermatch.backend.user.enums.Role;
import com.influencermatch.backend.user.repository.UserRepository;
import java.util.*;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.context.SecurityContextHolder;

class BrandServiceTest {
  final BrandProfileRepository profiles = mock(BrandProfileRepository.class);
  final BrandContextRepository contexts = mock(BrandContextRepository.class);
  final UserRepository users = mock(UserRepository.class);
  final ObjectMapper mapper = new ObjectMapper();
  final BrandService service = new BrandService(profiles, contexts, users, mapper);
  final com.influencermatch.backend.user.model.User owner = TestActors.user(Role.BRAND);
  final org.springframework.security.core.Authentication auth = TestActors.authenticate(owner);

  BrandRequest request(UUID userId) {
    return new BrandRequest(
        userId,
        "  Acme  ",
        "Beauty",
        List.of(" Skin ", "Skin", ""),
        null,
        null,
        List.of(" VN ", "VN"),
        null,
        null,
        List.of(Platform.TIKTOK, Platform.TIKTOK),
        null);
  }

  BrandProfile profile() {
    return BrandProfile.builder().id(UUID.randomUUID()).user(owner).businessName("Old").build();
  }

  BrandContext context(BrandProfile p) {
    return BrandContext.builder()
        .brandProfile(p)
        .contextVersion(1)
        .profileContext(mapper.createObjectNode())
        .learnedPatterns(mapper.createArrayNode())
        .evidenceRefs(mapper.createArrayNode())
        .build();
  }

  @BeforeEach
  void wireM4() {
    var embeddings = mock(com.influencermatch.backend.brand.embedding.BrandEmbeddingStore.class);
    when(embeddings.view(any()))
        .thenReturn(
            new com.influencermatch.backend.brand.embedding.BrandEmbeddingStore.View(
                "PENDING", "model", "version", null));
    org.springframework.test.util.ReflectionTestUtils.setField(service, "embeddings", embeddings);
    org.springframework.test.util.ReflectionTestUtils.setField(
        service,
        "lifecycle",
        new com.influencermatch.backend.brand.service.BrandContextLifecycle(
            contexts, mapper, embeddings));
    org.springframework.test.util.ReflectionTestUtils.setField(
        service, "em", mock(jakarta.persistence.EntityManager.class));
    when(contexts.saveAndFlush(any()))
        .thenAnswer(
            i -> {
              BrandContext c = i.getArgument(0);
              c.setId(UUID.randomUUID());
              return c;
            });
    when(profiles.lockForBilling(any())).thenAnswer(i -> profiles.findById(i.getArgument(0)));
  }

  @AfterEach
  void clear() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void createNormalizesListsAndCreatesInitialContext() {
    when(users.findById(owner.getId())).thenReturn(Optional.of(owner));
    when(profiles.save(any()))
        .thenAnswer(
            i -> {
              BrandProfile p = i.getArgument(0);
              p.setId(UUID.randomUUID());
              return p;
            });
    when(contexts.save(any())).thenAnswer(i -> i.getArgument(0));
    var result = service.create(request(null), auth);
    assertThat(result.businessName()).isEqualTo("Acme");
    assertThat(result.productCategories()).containsExactly("Skin");
    assertThat(result.preferredPlatforms()).containsExactly(Platform.TIKTOK);
    assertThat(result.m4Version()).isEqualTo(1);
    var saved = ArgumentCaptor.forClass(BrandContext.class);
    verify(contexts).saveAndFlush(saved.capture());
    assertThat(saved.getValue().getProfileContext().path("industry").asText()).isEqualTo("Beauty");
    assertThat(saved.getValue().getLearnedPatterns().isArray()).isTrue();
  }

  @Test
  void duplicateProfileDoesNotWriteContext() {
    when(users.findById(owner.getId())).thenReturn(Optional.of(owner));
    when(profiles.existsByUserId(owner.getId())).thenReturn(true);
    assertThatThrownBy(() -> service.create(request(null), auth))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.BRAND_ALREADY_EXISTS));
    verify(profiles, never()).save(any());
    verifyNoInteractions(contexts);
  }

  @Test
  void cannotCreateForAnotherUser() {
    assertThatThrownBy(() -> service.create(request(UUID.randomUUID()), auth))
        .isInstanceOf(ForbiddenException.class);
    verify(profiles, never()).save(any());
    verifyNoInteractions(contexts);
  }

  @Test
  void createMissingOwnerDoesNotPersistProfileOrContext() {
    assertThatThrownBy(() -> service.create(request(null), auth))
        .isInstanceOfSatisfying(BusinessException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));
    verify(profiles, never()).save(any());
    verifyNoInteractions(contexts);
  }

  @Test
  void createProfileSaveFailureDoesNotCreateContext() {
    when(users.findById(owner.getId())).thenReturn(Optional.of(owner));
    var failure = new org.springframework.dao.DataIntegrityViolationException("Profile insert failed");
    when(profiles.save(any())).thenThrow(failure);
    assertThatThrownBy(() -> service.create(request(null), auth)).isSameAs(failure);
    verifyNoInteractions(contexts);
  }

  @Test
  void updateRefreshesContextAndPreservesLearnedEvidence() {
    var p = profile();
    var c = context(p);
    c.setLearnedPatterns(mapper.createArrayNode().add("learned"));
    c.setEvidenceRefs(mapper.createArrayNode().add("evidence"));
    when(profiles.findById(p.getId())).thenReturn(Optional.of(p));
    when(contexts.findByBrandProfileId(p.getId())).thenReturn(Optional.of(c));
    var result =
        service.update(
            p.getId(),
            request(null),
            auth,
            com.influencermatch.backend.brand.service.BrandRevision.tag(
                p.getId(), p.getProfileRevision()));
    assertThat(result.m4Version()).isEqualTo(2);
    assertThat(c.getProfileContext().isEmpty()).isTrue();
    assertThat(c.getLearnedPatterns().get(0).asText()).isEqualTo("learned");
    assertThat(c.getEvidenceRefs().get(0).asText()).isEqualTo("evidence");
  }

  @Test
  void updateMeFindsProfileByUserAndUpdates() {
    var p = profile();
    var c = context(p);
    when(profiles.findByUserId(owner.getId())).thenReturn(Optional.of(p));
    when(profiles.findById(p.getId())).thenReturn(Optional.of(p));
    when(contexts.findByBrandProfileId(p.getId())).thenReturn(Optional.of(c));
    var result =
        service.updateMe(
            request(null),
            auth,
            com.influencermatch.backend.brand.service.BrandRevision.tag(
                p.getId(), p.getProfileRevision()));
    assertThat(result.m4Version()).isEqualTo(2);
    assertThat(p.getBusinessName()).isEqualTo("Acme");
  }

  @Test
  void foreignBrandCannotReadOrUpdate() {
    var p = profile();
    p.setUser(TestActors.user(Role.BRAND));
    when(profiles.findById(p.getId())).thenReturn(Optional.of(p));
    assertThatThrownBy(() -> service.get(p.getId(), auth)).isInstanceOf(ForbiddenException.class);
    assertThatThrownBy(
            () ->
                service.update(
                    p.getId(),
                    request(null),
                    auth,
                    com.influencermatch.backend.brand.service.BrandRevision.tag(
                        p.getId(), p.getProfileRevision())))
        .isInstanceOf(ForbiddenException.class);
    assertThat(p.getBusinessName()).isEqualTo("Old");
    verifyNoInteractions(contexts);
  }

  @Test
  void missingProfileReturnsSpecificError() {
    assertThatThrownBy(() -> service.get(UUID.randomUUID(), auth))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.BRAND_NOT_FOUND));
  }

  @Test
  void laterListPageContainsNoForeignRows() {
    when(profiles.existsByUserId(owner.getId())).thenReturn(true);
    var page = service.list(PageRequest.of(1, 1), auth);
    assertThat(page.items()).isEmpty();
    assertThat(page.totalElements()).isEqualTo(1);
    verify(profiles, never()).findAll(any(org.springframework.data.domain.Pageable.class));
  }

  private BrandProfile completeReadyProfile(String status) {
    return BrandProfile.builder()
        .id(UUID.randomUUID())
        .user(owner)
        .businessName("Acme Studio")
        .phoneNumber("0901234567")
        .industry("Beauty")
        .brandTone("Friendly")
        .productCategories(List.of("Skincare"))
        .targetAudiences(List.of("Gen Z"))
        .preferredPlatforms(List.of("TIKTOK"))
        .onboardingStatus(status)
        .profileRevision(2L)
        .build();
  }

  @Test
  @DisplayName("completeBrandProfile UTCID01 [N]: Valid incomplete profile becomes COMPLETED and increments revision")
  void completeBrandProfile_validMarksCompletedAndIncrementsRevision() {
    var p = completeReadyProfile("IN_PROGRESS");
    var c = context(p);
    when(profiles.findByUserId(owner.getId())).thenReturn(Optional.of(p));
    when(profiles.findById(p.getId())).thenReturn(Optional.of(p));
    when(contexts.findByBrandProfileId(p.getId())).thenReturn(Optional.of(c));

    var res = service.complete(
        auth, com.influencermatch.backend.brand.service.BrandRevision.tag(p.getId(), 2L));

    assertThat(res.onboardingStatus()).isEqualTo("COMPLETED");
    assertThat(res.profileRevision()).isEqualTo(3L);
    assertThat(res.onboardingCompletedAt()).isNotNull();
    verify(profiles).save(p);
  }

  @Test
  @DisplayName("completeBrandProfile UTCID02 [B]: Boundary single item in each required list succeeds")
  void completeBrandProfile_singleItemListsSucceed() {
    var p = completeReadyProfile("DRAFT");
    var c = context(p);
    when(profiles.findByUserId(owner.getId())).thenReturn(Optional.of(p));
    when(profiles.findById(p.getId())).thenReturn(Optional.of(p));
    when(contexts.findByBrandProfileId(p.getId())).thenReturn(Optional.of(c));

    var res = service.complete(
        auth, com.influencermatch.backend.brand.service.BrandRevision.tag(p.getId(), 2L));

    assertThat(res.onboardingStatus()).isEqualTo("COMPLETED");
    assertThat(res.productCategories()).hasSize(1);
    assertThat(res.targetAudiences()).hasSize(1);
    assertThat(res.preferredPlatforms()).hasSize(1);
  }

  @Test
  @DisplayName("completeBrandProfile UTCID03 [A]: Empty productCategories throws ProfileIncompleteException")
  void completeBrandProfile_emptyProductCategoriesThrowsProfileIncomplete() {
    var p = completeReadyProfile("IN_PROGRESS");
    p.setProductCategories(List.of());
    when(profiles.findByUserId(owner.getId())).thenReturn(Optional.of(p));
    when(profiles.findById(p.getId())).thenReturn(Optional.of(p));

    assertThatThrownBy(() -> service.complete(
        auth, com.influencermatch.backend.brand.service.BrandRevision.tag(p.getId(), 2L)))
        .isInstanceOfSatisfying(
            ProfileIncompleteException.class,
            ex -> assertThat(ex.fields()).containsKey("productCategories"));
    verify(profiles, never()).save(any());
  }

  @Test
  @DisplayName("completeBrandProfile UTCID04 [A]: Stale revision header throws BRAND_REVISION_CONFLICT")
  void completeBrandProfile_staleRevisionThrowsConflict() {
    var p = completeReadyProfile("IN_PROGRESS");
    when(profiles.findByUserId(owner.getId())).thenReturn(Optional.of(p));
    when(profiles.findById(p.getId())).thenReturn(Optional.of(p));

    assertThatThrownBy(() -> service.complete(
        auth, com.influencermatch.backend.brand.service.BrandRevision.tag(p.getId(), 1L)))
        .isInstanceOfSatisfying(
            BusinessException.class,
            ex -> assertThat(ex.code()).isEqualTo(ErrorCode.BRAND_REVISION_CONFLICT));
    verify(profiles, never()).save(any());
  }

  @Test
  @DisplayName("completeBrandProfile UTCID05 [N]: Already COMPLETED profile returns without revision increment or save")
  void completeBrandProfile_alreadyCompletedIsIdempotent() {
    var p = completeReadyProfile("COMPLETED");
    var c = context(p);
    when(profiles.findByUserId(owner.getId())).thenReturn(Optional.of(p));
    when(profiles.findById(p.getId())).thenReturn(Optional.of(p));
    when(contexts.findByBrandProfileId(p.getId())).thenReturn(Optional.of(c));

    var res = service.complete(
        auth, com.influencermatch.backend.brand.service.BrandRevision.tag(p.getId(), 2L));

    assertThat(res.onboardingStatus()).isEqualTo("COMPLETED");
    assertThat(res.profileRevision()).isEqualTo(2L);
    verify(profiles, never()).save(any());
  }

  @Test
  @DisplayName("TC-018: me() recovers missing BrandContext instead of failing with 404")
  void me_recoversMissingBrandContext() {
    var p = completeReadyProfile("PENDING");
    when(profiles.findByUserId(owner.getId())).thenReturn(Optional.of(p));
    when(contexts.findByBrandProfileId(p.getId())).thenReturn(Optional.empty());

    var res = service.me(auth);

    assertThat(res.id()).isEqualTo(p.getId());
    verify(contexts).saveAndFlush(any());
  }
}
