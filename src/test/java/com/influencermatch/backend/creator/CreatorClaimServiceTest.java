package com.influencermatch.backend.creator;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.influencermatch.backend.audit.service.AuditService;
import com.influencermatch.backend.auth.model.*;
import com.influencermatch.backend.auth.repository.ExternalIdentityRepository;
import com.influencermatch.backend.creator.dto.CreatorClaimDtos.*;
import com.influencermatch.backend.creator.enums.*;
import com.influencermatch.backend.creator.model.*;
import com.influencermatch.backend.creator.repository.*;
import com.influencermatch.backend.creator.service.CreatorClaimService;
import com.influencermatch.backend.creator.service.ClaimEvidenceImages;
import com.influencermatch.backend.exception.*;
import com.influencermatch.backend.exception.ValidationException;
import com.influencermatch.backend.user.enums.*;
import com.influencermatch.backend.user.model.User;
import com.influencermatch.backend.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import jakarta.validation.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

@ExtendWith(MockitoExtension.class)
class CreatorClaimServiceTest {
  @Mock CreatorRepository creators;
  @Mock CreatorMasterRepository masters;
  @Mock CreatorClaimRepository claims;
  @Mock ExternalIdentityRepository identities;
  @Mock UserRepository users;
  @Mock AuditService audit;
  @Mock EntityManager em;
  @Mock ClaimEvidenceImages evidenceImages;
  CreatorClaimService service;
  ValidatorFactory factory;
  User owner;
  Creator creator;

  @BeforeEach void setup() {
    factory = Validation.buildDefaultValidatorFactory();
    service = com.influencermatch.backend.support.CreatorServiceFixtures.wire(new CreatorClaimService(
        creators, masters, claims, identities, users, audit, em, factory.getValidator(), evidenceImages, Optional.empty()));
    owner = User.builder().id(UUID.randomUUID()).role(Role.CREATOR).status(UserStatus.ACTIVE).build();
    creator = Creator.builder().id(UUID.randomUUID()).build();
    lenient().when(masters.save(any())).thenAnswer(i->{CreatorMaster m=i.getArgument(0);m.setId(UUID.randomUUID());return m;});
    login(owner);
  }
  @AfterEach void cleanup() { SecurityContextHolder.clearContext(); factory.close(); }
  void login(User user) {
    SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities()));
  }
  void verified() {
    when(users.findById(owner.getId())).thenReturn(Optional.of(owner));
    owner.setEmailVerified(true);
  }
  void locked() { when(creators.findLockedById(creator.getId())).thenReturn(Optional.of(creator)); }
  ClaimRequest request() { return new ClaimRequest(List.of("https://example.test/proof"), "My channel", null); }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(ints = {0, 6})
  void claimCreatorProfile_UTCID06_07_rejectsEvidenceCountOutsideOneToFive(int count) {
    var links = java.util.stream.IntStream.range(0, count)
        .mapToObj(i -> "https://example.test/proof/" + i).toList();
    assertThatThrownBy(() -> service.claim(creator.getId(), new ClaimRequest(links, "My channel", null)))
        .isInstanceOf(count == 0 ? ValidationException.class : ConstraintViolationException.class);
    verifyNoInteractions(creators, masters, claims, audit, evidenceImages);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"master", "authorized"})
  void reviewManualOwnershipClaim_UTCID07_08_alreadyOwnedChannelCannotBeApproved(String ownership) {
    login(com.influencermatch.backend.support.TestActors.user(Role.DATA_MANAGER));
    locked();
    if (ownership.equals("master")) creator.setMaster(CreatorMaster.builder().id(UUID.randomUUID()).build());
    else creator.setSourceType(CreatorSourceType.AUTHORIZED);
    var claim = CreatorClaim.builder().id(UUID.randomUUID()).creator(creator).claimant(owner)
        .status(CreatorClaimStatus.PENDING).build();
    when(claims.findById(claim.getId())).thenReturn(Optional.of(claim));
    assertThatThrownBy(() -> service.review(claim.getId(), new ReviewRequest(
        Decision.APPROVED, "Verified", ReviewEvidenceType.SCREEN_SHARE, "Channel matched")))
        .isInstanceOfSatisfying(BusinessException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.CREATOR_ALREADY_LINKED));
    assertThat(creator.getAuthorizedAt()).isNull();
    verifyNoInteractions(masters);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"UTCID10_13", "UTCID11", "UTCID12"})
  void reviewManualOwnershipClaim_approvalPersistsOwnershipAndPreservesOtherDecisions(String caseId) {
    var reviewer = com.influencermatch.backend.support.TestActors.user(Role.DATA_MANAGER);
    login(reviewer);
    verified(); locked();
    var claim = CreatorClaim.builder().id(UUID.randomUUID()).creator(creator).claimant(owner)
        .status(CreatorClaimStatus.PENDING).build();
    when(claims.findById(claim.getId())).thenReturn(Optional.of(claim));
    var previous = CreatorClaim.builder().id(UUID.randomUUID()).creator(creator).claimant(owner)
        .status(CreatorClaimStatus.REJECTED).reason("Earlier rejection").build();
    when(masters.findByUserId(owner.getId())).thenReturn(Optional.of(CreatorMaster.builder()
        .id(UUID.randomUUID()).user(owner).status("ACTIVE").build()));
    when(claims.findByCreatorIdAndStatus(creator.getId(), CreatorClaimStatus.PENDING))
        .thenReturn(caseId.equals("UTCID12") ? List.of(previous) : List.of());
    CreatorInvitation invitation = CreatorInvitation.builder().id(UUID.randomUUID())
        .targetCreator(creator).status("PENDING").build();
    if (caseId.equals("UTCID11")) {
      var guard = (com.influencermatch.backend.creator.service.ManualClaimGuard)
          org.springframework.test.util.ReflectionTestUtils.getField(service, "guard");
      when(guard.invitations(creator, owner, claim)).thenReturn(List.of(invitation));
    }
    var result = service.review(claim.getId(), new ReviewRequest(
        Decision.APPROVED, "Verified control", ReviewEvidenceType.ACCOUNT_SETTINGS, "Channel matched"));
    assertThat(result.status()).as(caseId).isEqualTo(CreatorClaimStatus.APPROVED);
    assertThat(creator.getMaster()).isNotNull();
    assertThat(creator.getMaster().getUser()).isSameAs(owner);
    assertThat(creator.getMaster().getStatus()).isEqualTo("ACTIVE");
    assertThat(creator.getSourceType()).isEqualTo(CreatorSourceType.AUTHORIZED);
    assertThat(creator.getAuthorizedAt()).isNotNull();
    assertThat(claim.getReviewer()).isSameAs(reviewer);
    assertThat(claim.getReviewedAt()).isNotNull();
    if (caseId.equals("UTCID11")) assertThat(invitation.getStatus()).isEqualTo("ACCEPTED");
    assertThat(previous.getStatus()).isEqualTo(CreatorClaimStatus.REJECTED);
    assertThat(previous.getReason()).isEqualTo("Earlier rejection");
    verify(audit).record(eq("REVIEW_CREATOR_CLAIM"), eq("CreatorClaim"), eq(claim.getId()),
        eq(Map.of("status", "PENDING")),
        argThat(data -> data instanceof Map<?, ?> values && "APPROVED".equals(values.get("status"))
            && creator.getMaster().getId().equals(values.get("masterId"))), eq("Verified control"));
    verify(claims).flush();
  }

  @Test void reviewManualOwnershipClaim_UTCID14_expiredLinkedInvitationDoesNotAuthorize() {
    login(com.influencermatch.backend.support.TestActors.user(Role.DATA_MANAGER));
    locked();
    var invitation = CreatorInvitation.builder().id(UUID.randomUUID()).targetCreator(creator)
        .status("PENDING").expiresAt(java.time.LocalDateTime.of(2026, 1, 1, 0, 0)).build();
    var claim = CreatorClaim.builder().id(UUID.randomUUID()).creator(creator).claimant(owner)
        .invitation(invitation).status(CreatorClaimStatus.PENDING).build();
    when(claims.findById(claim.getId())).thenReturn(Optional.of(claim));
    var guard = (com.influencermatch.backend.creator.service.ManualClaimGuard)
        org.springframework.test.util.ReflectionTestUtils.getField(service, "guard");
    when(guard.invitations(creator, owner, claim))
        .thenThrow(new ConflictException(ErrorCode.INVITATION_EXPIRED, "Invitation expired"));
    assertThatThrownBy(() -> service.review(claim.getId(), new ReviewRequest(
        Decision.APPROVED, "Verified", ReviewEvidenceType.SCREEN_SHARE, "Matched")))
        .isInstanceOfSatisfying(ConflictException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.INVITATION_EXPIRED));
    assertThat(creator.getMaster()).isNull();
    assertThat(creator.getAuthorizedAt()).isNull();
    assertThat(claim.getStatus()).isEqualTo(CreatorClaimStatus.PENDING);
    verifyNoInteractions(masters, audit);
  }

  @Test
  @DisplayName("claimCreatorProfile UTCID01 [N]: Valid claim remains pending and records audit")
  void submissionWithValidEvidenceStaysPublicAndAudits() {
    verified(); locked();
    when(claims.saveAndFlush(any())).thenAnswer(i -> {
      CreatorClaim c = i.getArgument(0); c.setId(UUID.randomUUID()); return c;
    });
    var response = service.claim(creator.getId(), request());
    assertThat(response.status()).isEqualTo(CreatorClaimStatus.PENDING);
    assertThat(creator.getOwner()).isNull();
    assertThat(creator.getSourceType()).isEqualTo(CreatorSourceType.PUBLIC);
    verify(audit).record(eq("SUBMIT_CREATOR_CLAIM"), eq("CreatorClaim"), eq(response.id()), isNull(),
        eq(Map.of("status", "PENDING", "creatorId", creator.getId(), "claimantId", owner.getId())), anyString());
  }

  @Test
  @DisplayName("claimCreatorProfile UTCID05 [A]: Unverified creator is forbidden without saving a claim")
  void unverifiedEmailCannotClaim() {
    owner.setEmailVerified(false);
    when(users.findById(owner.getId())).thenReturn(Optional.of(owner));
    assertThatThrownBy(() -> service.claim(creator.getId(), request())).isInstanceOf(ForbiddenException.class);
    verify(claims, never()).saveAndFlush(any());
    verifyNoInteractions(audit);
  }

  @Test void inactiveCreatorCannotClaim() {
    User current = User.builder().role(Role.CREATOR).status(UserStatus.LOCKED).build();
    when(users.findById(owner.getId())).thenReturn(Optional.of(current));
    assertThatThrownBy(() -> service.claim(creator.getId(), request())).isInstanceOf(ConflictException.class);
  }

  @Test void approvalRejectsCompetitorAndRevocationClearsOwnership() {
    User reviewer = User.builder().id(UUID.randomUUID()).role(Role.DATA_MANAGER).status(UserStatus.ACTIVE).build();
    login(reviewer); verified(); locked();
    CreatorClaim claim = CreatorClaim.builder().id(UUID.randomUUID()).creator(creator).claimant(owner).status(CreatorClaimStatus.PENDING).build();
    CreatorClaim competing = CreatorClaim.builder().id(UUID.randomUUID()).creator(creator).claimant(owner).status(CreatorClaimStatus.PENDING).build();
    when(claims.findById(claim.getId())).thenReturn(Optional.of(claim));
    when(claims.findByCreatorIdAndStatus(creator.getId(), CreatorClaimStatus.PENDING)).thenReturn(List.of(claim, competing));
    service.review(claim.getId(), new ReviewRequest(
        Decision.APPROVED, "Checked ownership", ReviewEvidenceType.SCREEN_SHARE, "Matched the channel ID"));
    assertThat(creator.getOwner()).isSameAs(owner);
    assertThat(creator.getSourceType()).isEqualTo(CreatorSourceType.AUTHORIZED);
    assertThat(creator.getAuthorizedAt()).isNotNull();
    assertThat(competing.getStatus()).isEqualTo(CreatorClaimStatus.REJECTED);
    service.revoke(claim.getId(), new RevokeRequest("Ownership withdrawn"));
    assertThat(creator.getOwner()).isNull();
    assertThat(creator.getAuthorizedAt()).isNull();
    assertThat(creator.getSourceType()).isEqualTo(CreatorSourceType.PUBLIC);
    assertThat(claim.getStatus()).isEqualTo(CreatorClaimStatus.REVOKED);
  }

  @Test void rejectedClaimNeverAuthorizesChannel() {
    login(User.builder().id(UUID.randomUUID()).role(Role.ADMIN).status(UserStatus.ACTIVE).build());
    locked();
    CreatorClaim claim = CreatorClaim.builder().id(UUID.randomUUID()).creator(creator).claimant(owner).status(CreatorClaimStatus.PENDING).build();
    when(claims.findById(claim.getId())).thenReturn(Optional.of(claim));
    assertThat(service.review(claim.getId(), new ReviewRequest(
        Decision.REJECTED, "Insufficient proof", ReviewEvidenceType.NO_VALID_EVIDENCE,
        "Could not establish management access")).status())
        .isEqualTo(CreatorClaimStatus.REJECTED);
    assertThat(creator.getSourceType()).isEqualTo(CreatorSourceType.PUBLIC);
    assertThat(creator.getOwner()).isNull();
  }

  @Test void roleChangeDoesNotAllowAClaimantToReviewTheirOwnClaim() {
    owner.setRole(Role.DATA_MANAGER);
    login(owner);
    CreatorClaim claim = CreatorClaim.builder().id(UUID.randomUUID()).creator(creator)
        .claimant(owner).status(CreatorClaimStatus.PENDING).build();
    when(claims.findById(claim.getId())).thenReturn(Optional.of(claim));
    assertThatThrownBy(() -> service.review(claim.getId(), new ReviewRequest(
        Decision.REJECTED, "Reason", ReviewEvidenceType.NO_VALID_EVIDENCE, "Reviewed the submitted link")))
        .isInstanceOf(ForbiddenException.class);
    assertThat(claim.getStatus()).isEqualTo(CreatorClaimStatus.PENDING);
  }


  @Test void devMockIdentityIsNotAcceptedWhenMockServiceIsDisabled() {
    when(users.findById(owner.getId())).thenReturn(Optional.of(owner));
    lenient().when(identities.findByUserIdAndProvider(owner.getId(),ExternalIdentityProvider.DEV_MOCK))
        .thenReturn(Optional.of(ExternalIdentity.builder().provider(ExternalIdentityProvider.DEV_MOCK).user(owner).build()));
    assertThatThrownBy(()->service.claim(creator.getId(),request())).isInstanceOf(ForbiddenException.class);
    verify(identities).findByUserIdAndProvider(owner.getId(),ExternalIdentityProvider.DEV_MOCK);
    verifyNoInteractions(claims,audit);
  }

  @Test void missingChannelNeverCreatesClaim() {
    verified();
    assertThatThrownBy(()->service.claim(UUID.randomUUID(),request())).isInstanceOf(NotFoundException.class);
    verifyNoInteractions(claims,audit);
  }
  @Test void missingReviewTargetNeverAudits() {
    login(User.builder().id(UUID.randomUUID()).role(Role.DATA_MANAGER).status(UserStatus.ACTIVE).build());
    assertThatThrownBy(()->service.detail(UUID.randomUUID())).isInstanceOf(NotFoundException.class);
    verifyNoInteractions(audit);verify(claims,never()).save(any());
  }

  @Test void claimWithoutApplicableInvitationSavesPendingClaimWithNullInvitation() {
    verified();
    locked();
    when(claims.saveAndFlush(any())).thenAnswer(i -> {
      CreatorClaim c = i.getArgument(0);
      c.setId(UUID.randomUUID());
      return c;
    });

    ClaimResponse response = service.claim(creator.getId(), request());

    var captor = ArgumentCaptor.forClass(CreatorClaim.class);
    verify(claims).saveAndFlush(captor.capture());
    assertThat(captor.getValue().getInvitation()).isNull();
    assertThat(response.status()).isEqualTo(CreatorClaimStatus.PENDING);
  }

  @Test void claimRejectsAlreadyAuthorizedOrLinkedChannel() {
    verified();
    creator.setSourceType(CreatorSourceType.AUTHORIZED);
    creator.setMaster(CreatorMaster.builder().id(UUID.randomUUID()).build());
    locked();

    assertThatThrownBy(() -> service.claim(creator.getId(), request()))
        .isInstanceOfSatisfying(
            BusinessException.class,
            ex -> assertThat(ex.code()).isEqualTo(ErrorCode.CREATOR_ALREADY_LINKED));
    verify(claims, never()).saveAndFlush(any());
  }

  @Test void claimRejectsDuplicatePendingClaimForSameClaimantAndChannel() {
    verified();
    locked();
    when(claims.existsByCreatorIdAndClaimantIdAndStatus(
            creator.getId(), owner.getId(), CreatorClaimStatus.PENDING))
        .thenReturn(true);

    assertThatThrownBy(() -> service.claim(creator.getId(), request()))
        .isInstanceOfSatisfying(
            ConflictException.class,
            ex -> assertThat(ex.code()).isEqualTo(ErrorCode.CREATOR_CLAIM_CONFLICT));
    verify(claims, never()).saveAndFlush(any());
  }

  @Test void approvalWithoutValidEvidenceFailsBeforeReadingClaim() {
    login(com.influencermatch.backend.support.TestActors.user(Role.DATA_MANAGER));
    assertThatThrownBy(() -> service.review(UUID.randomUUID(), new ReviewRequest(
        Decision.APPROVED, "Approved", ReviewEvidenceType.NO_VALID_EVIDENCE, "No evidence")))
        .isInstanceOf(com.influencermatch.backend.exception.ValidationException.class).hasMessageContaining("valid evidence");
    verifyNoInteractions(claims, creators, audit);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(value = CreatorClaimStatus.class, names = {"APPROVED", "REJECTED", "REVOKED"})
  void reviewProcessedClaimPreservesDecisionAndOwnership(CreatorClaimStatus status) {
    login(com.influencermatch.backend.support.TestActors.user(Role.DATA_MANAGER));
    locked();
    var claim = CreatorClaim.builder().id(UUID.randomUUID()).creator(creator).claimant(owner).status(status).build();
    when(claims.findById(claim.getId())).thenReturn(Optional.of(claim));
    assertThatThrownBy(() -> service.review(claim.getId(), new ReviewRequest(
        Decision.REJECTED, "Reviewed", ReviewEvidenceType.NO_VALID_EVIDENCE, "No valid proof")))
        .isInstanceOfSatisfying(ConflictException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.CREATOR_CLAIM_CONFLICT));
    assertThat(claim.getStatus()).isEqualTo(status);
    assertThat(creator.getMaster()).isNull();
    verifyNoInteractions(audit);
    verify(claims, never()).save(any());
  }

  @Test void approvalWithInactiveMasterDoesNotAuthorizeOrAudit() {
    login(com.influencermatch.backend.support.TestActors.user(Role.DATA_MANAGER));
    verified(); locked();
    var claim = CreatorClaim.builder().id(UUID.randomUUID()).creator(creator).claimant(owner)
        .status(CreatorClaimStatus.PENDING).build();
    when(claims.findById(claim.getId())).thenReturn(Optional.of(claim));
    when(masters.findByUserId(owner.getId())).thenReturn(Optional.of(
        CreatorMaster.builder().id(UUID.randomUUID()).user(owner).status("INACTIVE").build()));
    assertThatThrownBy(() -> service.review(claim.getId(), new ReviewRequest(
        Decision.APPROVED, "Verified", ReviewEvidenceType.SCREEN_SHARE, "Channel matched")))
        .isInstanceOf(ForbiddenException.class).hasMessageContaining("Master is not active");
    assertThat(claim.getStatus()).isEqualTo(CreatorClaimStatus.PENDING);
    assertThat(creator.getMaster()).isNull();
    assertThat(creator.getAuthorizedAt()).isNull();
    verifyNoInteractions(audit);
  }

  @Test void rejectionStoresReviewerEvidenceReasonAndDecisionTime() {
    var reviewer = com.influencermatch.backend.support.TestActors.user(Role.DATA_MANAGER);
    login(reviewer); locked();
    var claim = CreatorClaim.builder().id(UUID.randomUUID()).creator(creator).claimant(owner)
        .status(CreatorClaimStatus.PENDING).build();
    when(claims.findById(claim.getId())).thenReturn(Optional.of(claim));
    var response = service.review(claim.getId(), new ReviewRequest(
        Decision.REJECTED, "Insufficient proof", ReviewEvidenceType.NO_VALID_EVIDENCE, "Channel ID differs"));
    assertThat(response.status()).isEqualTo(CreatorClaimStatus.REJECTED);
    assertThat(claim.getReviewer()).isSameAs(reviewer);
    assertThat(claim.getReviewedAt()).isNotNull();
    assertThat(claim.getReason()).isEqualTo("Insufficient proof");
    assertThat(claim.getReviewEvidenceType()).isEqualTo(ReviewEvidenceType.NO_VALID_EVIDENCE);
    assertThat(claim.getReviewVerificationNote()).isEqualTo("Channel ID differs");
    verify(audit).record(eq("REVIEW_CREATOR_CLAIM"), eq("CreatorClaim"), eq(claim.getId()),
        any(), any(), eq("Insufficient proof"));
    verifyNoInteractions(masters);
  }

  @Test void brandCannotReviewManualClaim() {
    login(com.influencermatch.backend.support.TestActors.user(Role.BRAND));
    assertThatThrownBy(() -> service.review(UUID.randomUUID(), new ReviewRequest(
        Decision.REJECTED, "Rejected", ReviewEvidenceType.NO_VALID_EVIDENCE, "No evidence")))
        .isInstanceOf(ForbiddenException.class);
    verifyNoInteractions(claims, creators, audit);
  }

}
