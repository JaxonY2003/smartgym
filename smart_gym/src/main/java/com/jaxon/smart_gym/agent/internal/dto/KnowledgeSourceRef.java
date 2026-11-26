package com.jaxon.smart_gym.agent.internal.dto;

import java.time.LocalDate;

public record KnowledgeSourceRef(
        long documentId,
        String title,
        String version,
        String sourceUrl,
        LocalDate publishedAt,
        double relevance) {
}
