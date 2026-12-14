package com.influencermatch.backend.user.service;

import com.influencermatch.backend.audit.service.AuditService;
import com.influencermatch.backend.exception.*;
import com.influencermatch.backend.security.permission.*;
import com.influencermatch.backend.user.dto.DeleteUserRequest;
import com.influencermatch.backend.user.enums.*;
import com.influencermatch.backend.user.repository.UserRepository;
import jakarta.validation.Validator;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN') and hasAuthority('DELETE_USER')")
public class AccountDeletionService {
  private final UserRepository users;
  private final AdminAccessGuard guard;
  private final JdbcTemplate db;
  private final AuditService audit;
  private final Validator validator;

  @Transactional
  public void delete(UUID id, DeleteUserRequest request) {
    Permissions.require(Permission.DELETE_USER);
    if (request == null || !validator.validate(request).isEmpty())
      throw new ValidationException("Confirm the account email and provide a reason (1-500 characters)");
    UUID actor = Permissions.actor().getId();
    var user = guard.lock(id, Permission.DELETE_USER);
    if (actor.equals(id)) throw new ValidationException("You cannot delete your own administrator account");
    if (!user.getEmail().equalsIgnoreCase(request.email()))
      throw new ValidationException("Confirmation email does not match the target account");
    if (user.getRole() == Role.ADMIN && user.getStatus() == UserStatus.ACTIVE
        && users.countByRoleAndStatus(Role.ADMIN, UserStatus.ACTIVE) <= 1)
      throw new BusinessException(ErrorCode.LAST_ACTIVE_ADMIN, "At least one active administrator is required");
    // Same lock order as registration: RBAC guard, target User, then email advisory lock.
    users.lockRegistrationEmail(user.getEmail());

    // Anonymous Google challenges have no user FK. Invalidate these before unlinking identities,
    // including any challenge using an older provider email for the same Google subject.
    db.update("""
        delete from google_login_session where user_id=? or lower(google_email)=lower(?)
          or google_subject in (select provider_subject from external_identity
                                where user_id=? and provider='GOOGLE')
        """, id, user.getEmail(), id);
    db.update("delete from creator_registration_invitation where lower(email)=lower(?)", user.getEmail());
    db.update("delete from creator_registration_invitation_delivery where lower(email)=lower(?)", user.getEmail());

    // Remove credentials and relinquish channel ownership, keeping catalog channels and history.
    // Lock channels in stable order so OAuth/claim writes cannot race with releasing ownership.
    db.queryForList("""
        select id from creator where master_id in
          (select id from creator_master where user_id=?) order by id for update
        """, UUID.class, id);
    db.update("""
        update creator_account_verification set status='REVOKED', access_token_encrypted=null,
          refresh_token_encrypted=null, token_expires_at=null
        where verified_by_user_id=? or creator_id in
          (select c.id from creator c join creator_master m on m.id=c.master_id where m.user_id=?)
        """, id, id);
    db.update("""
        update creator_claim set status='REVOKED', revoked_by_id=?, revoked_at=current_timestamp,
          revoke_reason='Account permanently deleted'
        where claimant_id=? and status in ('PENDING','APPROVED')
        """, actor, id);
    for (String table : new String[] {"creator_channel_metric_grant", "creator_channel_metric"})
      db.update("delete from " + table + " where master_id in (select id from creator_master where user_id=?)", id);
    db.update("""
        update shortlist_item set master_id=null where creator_id in
          (select c.id from creator c join creator_master m on m.id=c.master_id where m.user_id=?)
        """, id);
    db.update("""
        update relationship set master_id=null where creator_id in
          (select c.id from creator c join creator_master m on m.id=c.master_id where m.user_id=?)
        """, id);
    db.update("""
        update creator set master_id=null, source_type='PUBLIC', authorized_at=null, updated_at=current_timestamp
        where master_id in (select id from creator_master where user_id=?)
        """, id);
    db.update("update creator_master set status='SUSPENDED', updated_at=current_timestamp where user_id=?", id);

    // V73 cascades private authentication data and nulls business/audit references atomically.
    // Flush JPA deletion now: any unexpected FK/trigger failure rolls back everything above.
    var before = Map.of("email", user.getEmail(), "role", user.getRole().name());
    try {
      users.delete(user);
      users.flush();
    } catch (DataIntegrityViolationException e) {
      throw new BusinessException(ErrorCode.ACCOUNT_DELETE_BLOCKED,
          "Linked data prevents account deletion. No changes were saved.", e);
    }
    audit.recordAs(actor, "DELETE_USER", "User", id, before,
        Map.of("deleted", true, "businessHistoryRetained", true), request.reason());
  }
}
