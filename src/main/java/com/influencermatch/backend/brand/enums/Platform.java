package com.influencermatch.backend.brand.enums;

import com.influencermatch.backend.brand.controller.*;
import com.influencermatch.backend.brand.dto.*;
import com.influencermatch.backend.brand.model.*;
import com.influencermatch.backend.brand.repository.*;
import com.influencermatch.backend.brand.service.*;

public enum Platform {
  TIKTOK,
  INSTAGRAM,
  FACEBOOK,
  /** Legacy platform retained so existing records remain readable. */
  YOUTUBE
}
