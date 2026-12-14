package com.influencermatch.backend.creator.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.influencermatch.backend.creator.model.*;
import com.influencermatch.backend.creator.repository.*;
import com.influencermatch.backend.exception.*;
import com.influencermatch.backend.user.model.User;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class ManualClaimGuardTest {
  private void checkLinkedInvitation(long offsetSeconds, String status, ErrorCode expectedError) {
    var now = Instant.parse("2026-11-09T12:00:00Z");
    var repo = mock(CreatorInvitationRepository.class);
    var em = mock(jakarta.persistence.EntityManager.class);
    var guard = new ManualClaimGuard(null, null, repo, null, null, null, em,
        Clock.fixed(now, ZoneOffset.UTC), null);
    var creator = Creator.builder().id(UUID.randomUUID()).build();
    var claimant = User.builder().id(UUID.randomUUID()).email("creator@test.local").build();
    var invitation = CreatorInvitation.builder().id(UUID.randomUUID()).targetCreator(creator)
        .invitedEmail(claimant.getEmail()).status(status)
        .expiresAt(LocalDateTime.ofInstant(now.plusSeconds(offsetSeconds), ZoneOffset.UTC)).build();
    when(repo.findLockedById(invitation.getId())).thenReturn(Optional.of(invitation));
    var claim = CreatorClaim.builder().invitation(invitation).build();

    if (expectedError == null) {
      assertThat(guard.invitations(creator, claimant, claim)).containsExactly(invitation);
    } else {
      assertThatThrownBy(() -> guard.invitations(creator, claimant, claim))
          .isInstanceOfSatisfying(ConflictException.class,
              e -> assertThat(e.code()).isEqualTo(expectedError));
    }
    assertThat(invitation.getStatus()).isEqualTo(status);
    verify(repo).findLockedById(invitation.getId());
    verify(em).refresh(invitation);
    verify(repo, never()).save(any());
  }

  @Test
  @org.junit.jupiter.api.DisplayName("claimInvitationExpiry UTCID02 [B]: Invitation expiring one second later is eligible")
  void pendingInvitationOneSecondBeforeExpiryIsEligibleWithoutConsumption() {
    checkLinkedInvitation(1, "PENDING", null);
  }

  @Test
  @org.junit.jupiter.api.DisplayName("claimInvitationExpiry UTCID03 [B]: Invitation expired one second ago is rejected")
  void invitationExpiredOneSecondAgoIsRejectedWithoutConsumption() {
    checkLinkedInvitation(-1, "PENDING", ErrorCode.INVITATION_EXPIRED);
  }

  @Test
  @org.junit.jupiter.api.DisplayName("claimInvitationExpiry UTCID04 [A]: Processed invitation is rejected before consumption")
  void processedInvitationCannotBeConsumedAgain() {
    checkLinkedInvitation(1, "ACCEPTED", ErrorCode.INVITATION_ALREADY_PROCESSED);
  }

  @Test
  @org.junit.jupiter.api.DisplayName("claimInvitationExpiry UTCID01 [B]: Exact expiry is expired")
  void expiresAtNowIsExpiredAndNoInvitationIsConsumed() {
    var now = Instant.parse("2026-11-09T12:00:00Z");
    var repo = mock(CreatorInvitationRepository.class);
    var guard =
        new ManualClaimGuard(
            null,
            null,
            repo,
            null,
            null,
            null,
            mock(jakarta.persistence.EntityManager.class),
            Clock.fixed(now, ZoneOffset.UTC),
            null);
    var c = Creator.builder().id(UUID.randomUUID()).build();
    var u = User.builder().id(UUID.randomUUID()).email("creator@test.local").build();
    var i =
        CreatorInvitation.builder()
            .id(UUID.randomUUID())
            .targetCreator(c)
            .invitedEmail(u.getEmail())
            .expiresAt(LocalDateTime.ofInstant(now, ZoneOffset.UTC))
            .build();
    when(repo.findLockedById(i.getId())).thenReturn(Optional.of(i));
    var claim = CreatorClaim.builder().invitation(i).build();
    assertThatThrownBy(() -> guard.invitations(c, u, claim))
        .isInstanceOfSatisfying(
            ConflictException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.INVITATION_EXPIRED));
    assertThat(i.getStatus()).isEqualTo("PENDING");
  }
}
