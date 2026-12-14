package com.influencermatch.backend.discovery.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RelaxationSuggestion {
    private String dimension;
    private String title;
    private String fromLabel;
    private String toLabel;
    private long additionalCount;
    private Long minFollowers;
    private Long maxFollowers;
    private String platform;
    private String niche;
}
