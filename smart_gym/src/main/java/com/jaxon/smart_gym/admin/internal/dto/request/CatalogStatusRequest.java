package com.jaxon.smart_gym.admin.internal.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CatalogStatusRequest(@NotBlank @Size(max = 32) String status, @NotBlank @Size(max = 240) String reason) {
}
