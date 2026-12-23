package com.influencermatch.backend.copilot.dto;

public record CopilotFactDto(
    String id,
    String label,
    String value,
    String unit,
    String sourceRef,
    String observedAt) {}
