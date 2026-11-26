package com.jaxon.smart_gym.admin.internal.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateKnowledgeSourceRequest(
        @NotBlank @Size(max = 128) String sourceName,
        @NotBlank @Size(max = 1024) String sourceUrl) {
}
