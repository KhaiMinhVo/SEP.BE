package com.influencermatch.backend.creator.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CreatorCollectionRequestBody(
    @NotBlank @Pattern(regexp = "(?i)TIKTOK|INSTAGRAM|FACEBOOK") String platform,
    @NotBlank @Size(max = 2048) String profileUrl) {}
