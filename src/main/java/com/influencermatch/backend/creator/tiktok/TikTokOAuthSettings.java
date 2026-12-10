package com.influencermatch.backend.creator.tiktok;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("application.tiktok-oauth")
public record TikTokOAuthSettings(Mode mode, TikTokLoginProperties production) {
  public enum Mode { SANDBOX, PRODUCTION }

  public TikTokOAuthSettings {
    if (mode == null) mode = Mode.SANDBOX;
    if (production == null) production = new TikTokLoginProperties(false, null, null, null, null);
  }

  public boolean sandbox() {
    return mode == Mode.SANDBOX;
  }

  public TikTokLoginProperties select(TikTokLoginProperties sandbox) {
    return sandbox() ? sandbox : production;
  }
}
