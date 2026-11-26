package com.jaxon.smart_gym.admin.internal.dto.response;

import java.time.LocalDate;

public record AdminKnowledgeDocumentResponse(
        long id,
        String title,
        String documentType,
        String sourceName,
        String sourceUrl,
        String version,
        String status,
        LocalDate publishedAt,
        int chunkCount,
        int embeddedChunkCount) {
}
