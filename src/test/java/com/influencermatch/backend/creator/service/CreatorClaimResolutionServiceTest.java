package com.influencermatch.backend.creator.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.influencermatch.backend.creator.client.OAuthProofClient;
import com.influencermatch.backend.creator.dto.OAuthCallbackResponse;
import com.influencermatch.backend.creator.enums.CreatorSourceType;
import com.influencermatch.backend.creator.model.*;
import com.influencermatch.backend.creator.repository.*;
import com.influencermatch.backend.exception.ConflictException;
import com.influencermatch.backend.exception.ErrorCode;
import com.influencermatch.backend.relationship.repository.BrandCreatorRelationshipRepository;
import com.influencermatch.backend.relationship.repository.ShortlistItemRepository;
import com.influencermatch.backend.security.oauth.OAuthTokenEncryptionService;
import com.influencermatch.backend.user.enums.Role;
import com.influencermatch.backend.user.enums.UserStatus;
import com.influencermatch.backend.user.model.User;
import com.influencermatch.backend.user.repository.UserRepository;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CreatorClaimResolutionServiceTest {

  private CreatorRepository creatorRepository;
  private CreatorMasterRepository creatorMasterRepository;
  private CreatorInvitationRepository creatorInvitationRepository;
  private CreatorAccountVerificationRepository accountVerificationRepository;
  private CreatorProviderIdentityRepository providerIdentityRepository;
  private CreatorIdentityAuditRepository identityAuditRepository;
  private ShortlistItemRepository shortlistItemRepository;
  private BrandCreatorRelationshipRepository relationshipRepository;
  private UserRepository userRepository;
  private OAuthTokenEncryptionService tokenEncryptionService;
  private OAuthProofClient oAuthProofClient;

  private CreatorClaimResolutionService resolutionService;

  User actor() {
    return (User) org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication().getPrincipal();
  }
  void login(User user) {
    org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
      new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(user,null,user.getAuthorities()));
  }
  @org.junit.jupiter.api.AfterEach void clear() { org.springframework.security.core.context.SecurityContextHolder.clearContext(); }
  @BeforeEach
  void setUp() {
    login(User.builder().id(UUID.randomUUID()).email("koc@influencermatch.com").role(Role.CREATOR).status(UserStatus.ACTIVE).build());
    creatorRepository = mock(CreatorRepository.class);
    creatorMasterRepository = mock(CreatorMasterRepository.class);
    creatorInvitationRepository = mock(CreatorInvitationRepository.class);
    accountVerificationRepository = mock(CreatorAccountVerificationRepository.class);
    providerIdentityRepository = mock(CreatorProviderIdentityRepository.class);
    identityAuditRepository = mock(CreatorIdentityAuditRepository.class);
    shortlistItemRepository = mock(ShortlistItemRepository.class);
    relationshipRepository = mock(BrandCreatorRelationshipRepository.class);
    userRepository = mock(UserRepository.class);
    tokenEncryptionService = mock(OAuthTokenEncryptionService.class);
    oAuthProofClient = mock(OAuthProofClient.class);

    org.mockito.Mockito.lenient().when(userRepository.findLockedByEmail(org.mockito.ArgumentMatchers.anyString())).thenAnswer(i->Optional.of((User)org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication().getPrincipal()));
    resolutionService = com.influencermatch.backend.support.CreatorServiceFixtures.wire(new CreatorClaimResolutionService(
        creatorRepository,
        creatorMasterRepository,
        creatorInvitationRepository,
        accountVerificationRepository,
        providerIdentityRepository,
        identityAuditRepository,
        shortlistItemRepository,
        relationshipRepository,
        userRepository,
        tokenEncryptionService,
        oAuthProofClient
    ));
  }

  @Test
  void resolveClaim_tiktok_reconciled_after_username_change() {
    String rawToken = "invitation_token_tiktok";
    String tokenHash = CreatorInvitationService.hashToken(rawToken);

    UUID creatorId = UUID.randomUUID();
    Creator creator = Creator.builder()
        .id(creatorId)
        .platform("TIKTOK")
        .externalId("6631682124809076737")
        .userName("mixigaming")
        .displayName("Mixi Gaming")
        .sourceType(CreatorSourceType.PUBLIC)
        .master(null)
        .build();

    CreatorInvitation invitation = CreatorInvitation.builder()
        .id(UUID.randomUUID())
        .targetCreator(creator)
        .invitedEmail("koc@influencermatch.com")
        .tokenHash(tokenHash)
        .status("PENDING")
        .expiresAt(LocalDateTime.now().plusDays(5))
        .build();

    User claimantUser = User.builder()
        .id(UUID.randomUUID())
        .email("koc@influencermatch.com")
        .fullName("Do Mixi")
        .role(Role.CREATOR)
        .status(UserStatus.ACTIVE)
        .build();

    when(creatorInvitationRepository.findByTokenHash(tokenHash)).thenReturn(Optional.of(invitation));
    org.mockito.Mockito.lenient().when(creatorInvitationRepository.findLockedById(invitation.getId())).thenReturn(Optional.of(invitation));
    when(creatorRepository.findLockedById(creatorId)).thenReturn(Optional.of(creator));
    login(claimantUser);

    // KOC logged in with new username domixi, open_id as providerUserId
    when(oAuthProofClient.exchangeAndVerify(eq("TIKTOK"), eq("auth_code_tt"), eq("6631682124809076737"), eq("mixigaming")))
        .thenReturn(OAuthProofClient.ProofResult.builder()
            .providerUserId("open_id_tiktok_123")
            .providerUsername("domixi")
            .accessToken("tt_access_token")
            .refreshToken("tt_refresh_token")
            .tokenExpiresAt(LocalDateTime.now().plusHours(2))
            .rawProfileData(Map.of("username", "domixi"))
            .build());

    // Mock crawler service client resolving authorId
    com.influencermatch.backend.creator.client.CrawlerServiceClient mockCrawler =
        mock(com.influencermatch.backend.creator.client.CrawlerServiceClient.class);
    when(mockCrawler.resolveTikTokAuthor(eq("domixi"), eq("6631682124809076737")))
        .thenReturn(Optional.of(com.influencermatch.backend.creator.dto.CrawlerResolveAuthorResponse.builder()
            .status("success")
            .platform("TIKTOK")
            .authorId("6631682124809076737")
            .isMatched(true)
            .creatorInfo(new com.influencermatch.backend.creator.dto.CrawlerResolveAuthorResponse.CreatorInfo(
                "Độ Mixi", "https://avatar.test/domixi.jpg", 1000000L, 100L, 50000000L, 500L, "Bio", "", true, "https://tiktok.com/@domixi"))
            .build()));

    org.springframework.test.util.ReflectionTestUtils.setField(resolutionService, "crawlerServiceClient", mockCrawler);

    when(tokenEncryptionService.encrypt("tt_access_token")).thenReturn("enc_access_token");
    when(tokenEncryptionService.encrypt("tt_refresh_token")).thenReturn("enc_refresh_token");

    when(creatorMasterRepository.findByUserId(claimantUser.getId())).thenReturn(Optional.empty());
    when(creatorMasterRepository.save(any())).thenAnswer(i -> {
      CreatorMaster m = i.getArgument(0);
      m.setId(UUID.randomUUID());
      return m;
    });

    when(creatorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

    OAuthCallbackResponse response = resolutionService.resolveClaim("TIKTOK", "auth_code_tt", rawToken, claimantUser);

    assertThat(response).isNotNull();
    assertThat(response.getStatus()).isEqualTo("AUTHORIZED");
    assertThat(creator.getUserName()).isEqualTo("domixi");
    assertThat(creator.getDisplayName()).isEqualTo("Độ Mixi");
    assertThat(creator.getSourceType()).isEqualTo(CreatorSourceType.AUTHORIZED);

    verify(mockCrawler).resolveTikTokAuthor("domixi", "6631682124809076737");
    verify(creatorRepository, atLeastOnce()).save(creator);
  }

  @Test
  @org.junit.jupiter.api.DisplayName("resolveClaim UTCID01 [N]: Matching verified creator resolves pending invitation")
  void resolveClaim_success_flow() {
    String rawToken = "invitation_token_123";
    String tokenHash = CreatorInvitationService.hashToken(rawToken);

    UUID creatorId = UUID.randomUUID();
    Creator creator = Creator.builder()
        .id(creatorId)
        .platform("YOUTUBE")
        .externalId("UC_GENUINE_123")
        .userName("tech_pro")
        .displayName("Tech Pro")
        .sourceType(CreatorSourceType.PUBLIC)
        .master(null)
        .build();

    CreatorInvitation invitation = CreatorInvitation.builder()
        .id(UUID.randomUUID())
        .targetCreator(creator)
        .invitedEmail("koc@influencermatch.com")
        .tokenHash(tokenHash)
        .status("PENDING")
        .expiresAt(LocalDateTime.now().plusDays(5))
        .build();

    User claimantUser = User.builder()
        .id(UUID.randomUUID())
        .email("koc@influencermatch.com")
        .fullName("Tech Pro Influencer")
        .role(Role.CREATOR)
        .status(UserStatus.ACTIVE)
        .build();

    when(creatorInvitationRepository.findByTokenHash(tokenHash)).thenReturn(Optional.of(invitation));
    org.mockito.Mockito.lenient().when(creatorInvitationRepository.findLockedById(invitation.getId())).thenReturn(Optional.of(invitation));
    when(creatorRepository.findLockedById(creatorId)).thenReturn(Optional.of(creator));
    login(claimantUser);

    // Proof client matches external id
    when(oAuthProofClient.exchangeAndVerify(eq("YOUTUBE"), eq("auth_code_xyz"), eq("UC_GENUINE_123"), eq("tech_pro")))
        .thenReturn(OAuthProofClient.ProofResult.builder()
            .providerUserId("UC_GENUINE_123")
            .providerUsername("tech_pro")
            .accessToken("raw_access_token")
            .refreshToken("raw_refresh_token")
            .tokenExpiresAt(LocalDateTime.now().plusHours(2))
            .rawProfileData(Map.of("channelTitle", "Tech Pro"))
            .build());

    when(tokenEncryptionService.encrypt("raw_access_token")).thenReturn("enc_access_token");
    when(tokenEncryptionService.encrypt("raw_refresh_token")).thenReturn("enc_refresh_token");

    when(creatorMasterRepository.findByUserId(claimantUser.getId())).thenReturn(Optional.empty());
    when(creatorMasterRepository.save(any())).thenAnswer(i -> {
      CreatorMaster m = i.getArgument(0);
      m.setId(UUID.randomUUID());
      return m;
    });

    when(creatorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

    OAuthCallbackResponse response = resolutionService.resolveClaim(
        "YOUTUBE", "auth_code_xyz", rawToken, claimantUser);

    verify(userRepository, never()).save(any());
    assertThat(response.getStatus()).isEqualTo("AUTHORIZED");
    assertThat(response.getCreatorId()).isEqualTo(creatorId);
    assertThat(response.getMasterId()).isNotNull();

    // Verify creator updated to AUTHORIZED and linked to master
    assertThat(creator.getMaster()).isNotNull();
    assertThat(creator.getSourceType()).isEqualTo(CreatorSourceType.AUTHORIZED);
    assertThat(creator.getAuthorizedAt()).isNotNull();

    // Verify verification record
    ArgumentCaptor<CreatorAccountVerification> verCaptor =
        ArgumentCaptor.forClass(CreatorAccountVerification.class);
    verify(accountVerificationRepository).save(verCaptor.capture());
    CreatorAccountVerification ver = verCaptor.getValue();
    assertThat(ver.getAccessTokenEncrypted()).isEqualTo("enc_access_token");
    assertThat(ver.getRefreshTokenEncrypted()).isEqualTo("enc_refresh_token");
    assertThat(ver.getStatus()).isEqualTo("ACTIVE");

    // Verify provider identity
    verify(providerIdentityRepository).save(any());

    // Verify invitation accepted
    assertThat(invitation.getStatus()).isEqualTo("ACCEPTED");
    verify(creatorInvitationRepository).save(invitation);

    // Verify audit log
    verify(identityAuditRepository).save(any());

    // Verify dual reference updates
    verify(shortlistItemRepository).updateMasterForCreator(eq(creatorId), any());
    verify(relationshipRepository).updateMasterForCreator(eq(creatorId), any());
  }

  @Test
  void resolveClaim_identityMismatch_throwsConflict() {
    String rawToken = "invitation_token_mismatch";
    String tokenHash = CreatorInvitationService.hashToken(rawToken);

    UUID creatorId = UUID.randomUUID();
    Creator creator = Creator.builder()
        .id(creatorId)
        .platform("YOUTUBE")
        .externalId("UC_TARGET_ID")
        .userName("channel_a")
        .sourceType(CreatorSourceType.PUBLIC)
        .build();

    CreatorInvitation invitation = CreatorInvitation.builder()
        .id(UUID.randomUUID())
        .targetCreator(creator)
        .invitedEmail("koc@influencermatch.com")
        .tokenHash(tokenHash)
        .status("PENDING")
        .expiresAt(LocalDateTime.now().plusDays(5))
        .build();

    when(creatorInvitationRepository.findByTokenHash(tokenHash)).thenReturn(Optional.of(invitation));
    org.mockito.Mockito.lenient().when(creatorInvitationRepository.findLockedById(invitation.getId())).thenReturn(Optional.of(invitation));
    when(creatorRepository.findLockedById(creatorId)).thenReturn(Optional.of(creator));

    // Proof client returns DIFFERENT channel id
    when(oAuthProofClient.exchangeAndVerify(any(), any(), any(), any()))
        .thenReturn(OAuthProofClient.ProofResult.builder()
            .providerUserId("UC_DIFFERENT_CHANNEL_HACKER")
            .providerUsername("different_user")
            .build());

    assertThatThrownBy(() -> resolutionService.resolveClaim(
        "YOUTUBE", "code_fake", rawToken, actor()))
        .isInstanceOf(ConflictException.class)
        .satisfies(e -> assertThat(((ConflictException) e).code()).isEqualTo(ErrorCode.IDENTITY_MISMATCH));

    verify(creatorMasterRepository, never()).save(any());
  }

  @Test
  void resolveClaim_alreadyClaimed_throwsConflict() {
    String rawToken = "invitation_token_claimed";
    String tokenHash = CreatorInvitationService.hashToken(rawToken);

    UUID creatorId = UUID.randomUUID();
    Creator creator = Creator.builder()
        .id(creatorId)
        .platform("TIKTOK")
        .externalId("tt_123")
        .userName("tt_koc")
        .master(CreatorMaster.builder().id(UUID.randomUUID()).build())
        .sourceType(CreatorSourceType.AUTHORIZED)
        .build();

    CreatorInvitation invitation = CreatorInvitation.builder()
        .id(UUID.randomUUID())
        .targetCreator(creator)
        .invitedEmail("koc@influencermatch.com")
        .tokenHash(tokenHash)
        .status("PENDING")
        .expiresAt(LocalDateTime.now().plusDays(5))
        .build();

    when(creatorInvitationRepository.findByTokenHash(tokenHash)).thenReturn(Optional.of(invitation));
    org.mockito.Mockito.lenient().when(creatorInvitationRepository.findLockedById(invitation.getId())).thenReturn(Optional.of(invitation));
    when(creatorRepository.findLockedById(creatorId)).thenReturn(Optional.of(creator));

    assertThatThrownBy(() -> resolutionService.resolveClaim(
        "TIKTOK", "code_123", rawToken, actor()))
        .isInstanceOf(ConflictException.class)
        .satisfies(e -> assertThat(((ConflictException) e).code()).isEqualTo(ErrorCode.CREATOR_ALREADY_LINKED));

    verify(oAuthProofClient, never()).exchangeAndVerify(any(), any(), any(), any());
  }
  @Test void resolveClaim_UTCID06_authenticatedActorWithNullExplicitUserIsRejected() {
    assertThatThrownBy(() -> resolutionService.resolveClaim("YOUTUBE", "code", "token", null))
        .isInstanceOf(com.influencermatch.backend.exception.ForbiddenException.class);
    verifyNoInteractions(creatorInvitationRepository, creatorRepository, oAuthProofClient, creatorMasterRepository);
  }

  @Test void resolveClaim_UTCID09_inactiveActorIsRejectedBeforeTokenLookup() {
    var user = actor();
    user.setStatus(UserStatus.DISABLED);
    assertThatThrownBy(() -> resolutionService.resolveClaim("YOUTUBE", "code", "token", user))
        .isInstanceOf(com.influencermatch.backend.exception.BusinessException.class)
        .satisfies(e -> assertThat(((com.influencermatch.backend.exception.BusinessException) e).code())
            .isEqualTo(ErrorCode.UNAUTHENTICATED));
    verifyNoInteractions(creatorInvitationRepository, creatorRepository, oAuthProofClient, creatorMasterRepository);
  }

  @Test void resolveClaim_UTCID12_missingInvitationTokenHashDoesNotExchangeCode() {
    assertThatThrownBy(() -> resolutionService.resolveClaim("YOUTUBE", "code", "unknown-token", actor()))
        .isInstanceOf(com.influencermatch.backend.exception.ResourceNotFoundException.class);
    verify(creatorInvitationRepository).findByTokenHash(CreatorInvitationService.hashToken("unknown-token"));
    verifyNoInteractions(creatorRepository, oAuthProofClient, creatorMasterRepository);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"UTCID13", "UTCID15", "UTCID16", "UTCID17"})
  void resolveClaim_missingOrRetargetedLockedRecordsNeverAuthorize(String caseId) {
    var user = actor();
    var channel = Creator.builder().id(UUID.randomUUID()).platform("YOUTUBE").externalId("UC_TARGET").build();
    var invitation = CreatorInvitation.builder().id(UUID.randomUUID()).targetCreator(channel)
        .invitedEmail(user.getEmail()).status("PENDING").expiresAt(LocalDateTime.now().plusDays(1)).build();
    when(creatorInvitationRepository.findByTokenHash(anyString())).thenReturn(Optional.of(invitation));
    if (caseId.equals("UTCID13")) {
      when(userRepository.findLockedByEmail(user.getEmail())).thenReturn(Optional.empty());
    } else if (!caseId.equals("UTCID15")) {
      when(creatorRepository.findLockedById(channel.getId())).thenReturn(Optional.of(channel));
      if (caseId.equals("UTCID17")) {
        var retargeted = CreatorInvitation.builder().id(invitation.getId())
            .targetCreator(Creator.builder().id(UUID.randomUUID()).platform("YOUTUBE").build())
            .invitedEmail(user.getEmail()).status("PENDING").expiresAt(invitation.getExpiresAt()).build();
        when(creatorInvitationRepository.findLockedById(invitation.getId())).thenReturn(Optional.of(retargeted));
      }
    }
    Class<? extends Throwable> expected = caseId.equals("UTCID13")
        ? com.influencermatch.backend.exception.ForbiddenException.class
        : caseId.equals("UTCID17") ? com.influencermatch.backend.exception.ValidationException.class
        : com.influencermatch.backend.exception.ResourceNotFoundException.class;
    assertThatThrownBy(() -> resolutionService.resolveClaim("YOUTUBE", "code", "token", user))
        .as(caseId).isInstanceOf(expected);
    assertThat(channel.getMaster()).isNull();
    assertThat(invitation.getStatus()).isEqualTo("PENDING");
    verify(creatorRepository, never()).save(any());
    verify(creatorInvitationRepository, never()).save(any());
    verifyNoInteractions(oAuthProofClient, creatorMasterRepository, accountVerificationRepository,
        providerIdentityRepository, identityAuditRepository, shortlistItemRepository, relationshipRepository);
  }

  @Test void anonymousCallbackCannotCreateAnAccount() {
    org.springframework.security.core.context.SecurityContextHolder.clearContext();
    assertThatThrownBy(()->resolutionService.resolveClaim("TIKTOK","code","token",null))
        .isInstanceOf(com.influencermatch.backend.exception.BusinessException.class);
    verifyNoInteractions(userRepository,creatorInvitationRepository,creatorRepository,oAuthProofClient);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.NullAndEmptySource
  @org.junit.jupiter.params.provider.ValueSource(strings = {" ", "\t"})
  void missingAuthorizationCodeFailsBeforeTokenLookup(String code) {
    assertThatThrownBy(() -> resolutionService.resolveClaim("YOUTUBE", code, "token", actor()))
        .isInstanceOf(com.influencermatch.backend.exception.ValidationException.class);
    verifyNoInteractions(creatorInvitationRepository, creatorRepository, oAuthProofClient, creatorMasterRepository);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.NullAndEmptySource
  @org.junit.jupiter.params.provider.ValueSource(strings = {" ", "\t"})
  void missingInvitationTokenFailsBeforeTokenLookup(String token) {
    assertThatThrownBy(() -> resolutionService.resolveClaim("YOUTUBE", "code", token, actor()))
        .isInstanceOf(com.influencermatch.backend.exception.ValidationException.class);
    verifyNoInteractions(creatorInvitationRepository, creatorRepository, oAuthProofClient, creatorMasterRepository);
  }

  @Test void explicitUserCannotImpersonateAuthenticatedClaimant() {
    var another = User.builder().id(UUID.randomUUID()).role(Role.CREATOR).status(UserStatus.ACTIVE).build();
    assertThatThrownBy(() -> resolutionService.resolveClaim("YOUTUBE", "code", "token", another))
        .isInstanceOf(com.influencermatch.backend.exception.ForbiddenException.class);
    verifyNoInteractions(creatorInvitationRepository, creatorRepository, oAuthProofClient, creatorMasterRepository);
  }
  @Test void unverifiedCreatorCannotUseCallback() {
    var user=actor();user.setEmailVerified(false);
    assertThatThrownBy(()->resolutionService.resolveClaim("TIKTOK","code","token",user))
        .isInstanceOf(com.influencermatch.backend.exception.ForbiddenException.class);
    verifyNoInteractions(userRepository,creatorInvitationRepository,oAuthProofClient);
  }
  @Test
  @org.junit.jupiter.api.DisplayName("resolveClaim UTCID03 [A]: Invitation for another email is forbidden")
  void callbackCannotConsumeInvitationSentToAnotherEmail() {
    var invitation=CreatorInvitation.builder().id(UUID.randomUUID()).invitedEmail("other@example.test")
        .status("PENDING").expiresAt(LocalDateTime.now().plusDays(1)).build();
    when(creatorInvitationRepository.findByTokenHash(anyString())).thenReturn(Optional.of(invitation));
    org.mockito.Mockito.lenient().when(creatorInvitationRepository.findLockedById(invitation.getId())).thenReturn(Optional.of(invitation));
    assertThatThrownBy(()->resolutionService.resolveClaim("TIKTOK","code","token",actor()))
        .isInstanceOf(com.influencermatch.backend.exception.ForbiddenException.class);
    verify(userRepository,never()).save(any());verifyNoInteractions(creatorMasterRepository,creatorRepository,oAuthProofClient);
    assertThat(invitation.getStatus()).isEqualTo("PENDING");
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings={"email","platform","status","expiry","userDisabled","userUnverified","userRole"})
  void rechecksRefreshedStateUnderLocksBeforeAnyBusinessWrites(String change) {
    User user=actor();
    var channel=Creator.builder().id(UUID.randomUUID()).platform("TIKTOK").externalId("tt-locked")
        .userName("target").sourceType(CreatorSourceType.PUBLIC).build();
    var invitation=CreatorInvitation.builder().id(UUID.randomUUID()).targetCreator(channel).invitedEmail(user.getEmail())
        .status("PENDING").expiresAt(LocalDateTime.now().plusDays(1)).build();
    when(creatorInvitationRepository.findByTokenHash(anyString())).thenReturn(Optional.of(invitation));
    when(creatorInvitationRepository.findLockedById(invitation.getId())).thenReturn(Optional.of(invitation));
    when(creatorRepository.findLockedById(channel.getId())).thenReturn(Optional.of(channel));
    var entityManager=(jakarta.persistence.EntityManager)org.springframework.test.util.ReflectionTestUtils.getField(resolutionService,"em");
    doAnswer(call->{
      Object refreshed=call.getArgument(0);
      if(refreshed==user) {
        if(change.equals("userDisabled"))user.setStatus(UserStatus.DISABLED);
        if(change.equals("userUnverified"))user.setEmailVerified(false);
        if(change.equals("userRole"))user.setRole(Role.BRAND);
      }
      if(refreshed==invitation) {
        if(change.equals("email"))invitation.setInvitedEmail("another@example.test");
        if(change.equals("status"))invitation.setStatus("ACCEPTED");
        if(change.equals("expiry"))invitation.setExpiresAt(LocalDateTime.now().minusDays(1));
      }
      if(refreshed==channel && change.equals("platform"))channel.setPlatform("FACEBOOK");
      return null;
    }).when(entityManager).refresh(any());
    assertThatThrownBy(()->resolutionService.resolveClaim("TIKTOK","code","token",user))
        .isInstanceOf(com.influencermatch.backend.exception.BusinessException.class);
    verifyNoInteractions(oAuthProofClient,creatorMasterRepository,accountVerificationRepository,
        providerIdentityRepository,identityAuditRepository,shortlistItemRepository,relationshipRepository);
    verify(creatorRepository,never()).save(any());verify(creatorInvitationRepository,never()).save(any());
    var order=inOrder(userRepository,entityManager,creatorRepository,creatorInvitationRepository);
    order.verify(userRepository).findLockedByEmail(anyString());order.verify(entityManager).refresh(user);
    if(!change.startsWith("user")) {
      order.verify(creatorRepository).findLockedById(channel.getId());order.verify(entityManager).refresh(channel);
      order.verify(creatorInvitationRepository).findLockedById(invitation.getId());order.verify(entityManager).refresh(invitation);
    }
  }

  @Test
  void resolveClaim_invitationExpiresAtExactClockNow_throwsInvitationExpired() {
    java.time.Instant fixedInstant = java.time.Instant.parse("2026-11-26T12:00:00Z");
    java.time.Clock fixedClock = java.time.Clock.fixed(fixedInstant, java.time.ZoneOffset.UTC);
    org.springframework.test.util.ReflectionTestUtils.setField(resolutionService, "clock", fixedClock);

    String rawToken = "expiring_now_token";
    String tokenHash = CreatorInvitationService.hashToken(rawToken);
    UUID creatorId = UUID.randomUUID();
    Creator creator = Creator.builder()
        .id(creatorId).platform("YOUTUBE").externalId("UC_1").userName("ch_1")
        .sourceType(CreatorSourceType.PUBLIC).build();
    CreatorInvitation invitation = CreatorInvitation.builder()
        .id(UUID.randomUUID()).targetCreator(creator)
        .invitedEmail("koc@influencermatch.com").tokenHash(tokenHash)
        .status("PENDING").expiresAt(LocalDateTime.now(fixedClock)).build();

    when(creatorInvitationRepository.findByTokenHash(tokenHash)).thenReturn(Optional.of(invitation));
    when(creatorInvitationRepository.findLockedById(invitation.getId())).thenReturn(Optional.of(invitation));
    when(creatorRepository.findLockedById(creatorId)).thenReturn(Optional.of(creator));

    assertThatThrownBy(() -> resolutionService.resolveClaim("YOUTUBE", "code", rawToken, actor()))
        .isInstanceOfSatisfying(ConflictException.class,
            ex -> assertThat(ex.code()).isEqualTo(ErrorCode.INVITATION_EXPIRED));
    verifyNoInteractions(oAuthProofClient);
  }

  @Test
  void resolveClaim_platformDiffersFromInvitation_throwsValidationException() {
    String rawToken = "platform_mismatch_token";
    String tokenHash = CreatorInvitationService.hashToken(rawToken);
    Creator creator = Creator.builder()
        .id(UUID.randomUUID()).platform("YOUTUBE").externalId("UC_2").userName("ch_2")
        .sourceType(CreatorSourceType.PUBLIC).build();
    CreatorInvitation invitation = CreatorInvitation.builder()
        .id(UUID.randomUUID()).targetCreator(creator)
        .invitedEmail("koc@influencermatch.com").tokenHash(tokenHash)
        .status("PENDING").expiresAt(LocalDateTime.now().plusDays(1)).build();

    when(creatorInvitationRepository.findByTokenHash(tokenHash)).thenReturn(Optional.of(invitation));

    assertThatThrownBy(() -> resolutionService.resolveClaim("TIKTOK", "code", rawToken, actor()))
        .isInstanceOf(com.influencermatch.backend.exception.ValidationException.class);
    verifyNoInteractions(oAuthProofClient);
  }

  @Test
  void resolveClaim_invitationAlreadyProcessed_throwsConflict() {
    String rawToken = "processed_token";
    String tokenHash = CreatorInvitationService.hashToken(rawToken);
    UUID creatorId = UUID.randomUUID();
    Creator creator = Creator.builder()
        .id(creatorId).platform("YOUTUBE").externalId("UC_3").userName("ch_3")
        .sourceType(CreatorSourceType.PUBLIC).build();
    CreatorInvitation invitation = CreatorInvitation.builder()
        .id(UUID.randomUUID()).targetCreator(creator)
        .invitedEmail("koc@influencermatch.com").tokenHash(tokenHash)
        .status("ACCEPTED").expiresAt(LocalDateTime.now().plusDays(1)).build();

    when(creatorInvitationRepository.findByTokenHash(tokenHash)).thenReturn(Optional.of(invitation));
    when(creatorInvitationRepository.findLockedById(invitation.getId())).thenReturn(Optional.of(invitation));
    when(creatorRepository.findLockedById(creatorId)).thenReturn(Optional.of(creator));

    assertThatThrownBy(() -> resolutionService.resolveClaim("YOUTUBE", "code", rawToken, actor()))
        .isInstanceOfSatisfying(ConflictException.class,
            ex -> assertThat(ex.code()).isEqualTo(ErrorCode.INVITATION_ALREADY_PROCESSED));
    verifyNoInteractions(oAuthProofClient);
  }

}
