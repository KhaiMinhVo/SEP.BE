package com.influencermatch.backend.creator.metrics;

import java.time.Instant;
import java.util.Set;

record MetricGrant(
    String mode, String subject, String token, String refreshToken, Set<String> scopes,
    Instant expiresAt, Instant refreshExpiresAt, boolean upgrade, boolean insights) {
  @Override public String toString() { return "MetricGrant[" + mode + ", redacted]"; }
}
