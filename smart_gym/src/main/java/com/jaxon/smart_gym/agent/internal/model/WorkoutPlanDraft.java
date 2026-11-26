package com.jaxon.smart_gym.agent.internal.model;

import java.util.List;

import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record WorkoutPlanDraft(
        @NotNull @Valid WorkoutPlanCreateRequest workoutPlan,

        @NotNull @Size(max = 10) List<@NotBlank @Size(max = 500) String> warnings,

        @NotNull @Size(max = 10) List<@NotBlank @Size(max = 500) String> assumptions) {

}
