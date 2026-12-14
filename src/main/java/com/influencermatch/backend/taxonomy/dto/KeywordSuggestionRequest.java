package com.influencermatch.backend.taxonomy.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record KeywordSuggestionRequest(
    @NotBlank @Size(max = 100) String name,
    @Size(max = 500) String description) {
  public KeywordSuggestionRequest {
    name = name == null ? null : name.strip();
    description = description == null ? "" : description.strip();
  }
}
