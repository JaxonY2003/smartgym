package com.jaxon.smart_gym.admin.internal.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record ReviewExerciseRequest(
        @NotNull Boolean eligible,
        @NotBlank @Size(max = 500) String reason) {}
