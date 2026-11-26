package com.jaxon.smart_gym.admin.internal.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record CreateKnowledgeDocumentRequest(
        @NotNull @Positive Long sourceId,
        @NotBlank @Size(max = 255) String title,
        @NotBlank @Size(max = 64) String documentType,
        @NotBlank @Size(max = 64) String version,
        @NotBlank @Size(max = 20_000) String markdown) {

}
