package com.influencermatch.backend.creator.tiktok;

import com.influencermatch.backend.creator.client.provider.TikTokSandboxProofProvider;
import com.influencermatch.backend.creator.metrics.ScheduledChannelMetrics;
import com.influencermatch.backend.exception.*;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@RequiredArgsConstructor
public class TikTokOAuthService {
  private final TikTokSessionStore store;
  private final TikTokSandboxProofProvider provider;
  private final TikTokOwnershipService ownership;
  private final TikTokIdentityResolver resolver;
  private final ScheduledChannelMetrics metrics;

  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public TikTokDtos.Callback callback(
      String state, String code, String error, Map<String, String> cookies) {
    var reservation = store.reserve(state, cookies).unwrap();
    var id = reservation.sessionId();
    boolean sandbox = reservation.mode() == TikTokOAuthSettings.Mode.SANDBOX;
    try {
      if (error != null)
        throw new BusinessException(
            ErrorCode.TIKTOK_AUTHORIZATION_REJECTED, "TikTok authorization was denied");
      var grant = sandbox && metrics.enabled("TIKTOK") ? provider.authorize(code) : null;
      var proof = sandbox
          ? (grant == null ? provider.verify(code) : grant.account())
          : provider.authorize(code, reservation.credentials()).account();
      var target = store.resolutionTarget(id);
      var identity = java.util.Optional.<TikTokIdentityResolver.Identity>empty();
      if (target.standalone() || target.externalId() != null) {
        try {
          identity = resolver.resolve(proof, target.externalId());
        } catch (BusinessException ex) {
          if (ex.code() != ErrorCode.TIKTOK_IDENTITY_RESOLUTION_FAILED) throw ex;
        }
      }
      if (identity.isEmpty()) return ownership.manualResolution(id, proof).unwrap();
      var matched = identity.get();
      var result = ownership.apply(id, proof, matched).unwrap();
      if (grant != null && "AUTHORIZED".equals(result.status()))
        metrics.tiktokLinked(result.creatorId(), result.masterId(), matched.authorId(), grant);
      return result;
    } catch (RuntimeException ex) {
      store.fail(id);
      throw ex;
    }
  }
}
