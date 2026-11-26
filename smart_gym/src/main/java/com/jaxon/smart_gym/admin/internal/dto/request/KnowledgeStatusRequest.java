package com.jaxon.smart_gym.admin.internal.dto.request;

import com.jaxon.smart_gym.admin.internal.domain.AdminKnowledgeStatus;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record KnowledgeStatusRequest(@NotNull AdminKnowledgeStatus status, @NotBlank @Size(max = 240) String reason) {
}
