package com.jaxon.smart_gym.admin.internal.dto.request;

import java.util.List;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

/** 完整替换动作资料；允许先存为未审核条目。null 集合表示尚未维护。 */
public record SaveExerciseRequest(
        @NotBlank @Size(max = 128) String name,
        @Size(max = 128) String englishName,
        @Size(max = 1000) String description,
        @NotBlank @Pattern(regexp = "BEGINNER|INTERMEDIATE|ADVANCED") String difficulty,
        @PositiveOrZero @Max(3600) Integer defaultRestSeconds,
        @Size(max = 10000) String instructions,
        @Size(max = 100) List<@NotBlank @Size(max = 200) String> contraindications,
        @Size(max = 100) List<@NotNull @Valid MuscleLink> muscles,
        @Size(max = 100) List<@NotNull @Valid EquipmentLink> equipment) {

    public record MuscleLink(
            @NotNull @Positive Long muscleGroupId,
            @NotBlank @Pattern(regexp = "PRIMARY|SECONDARY") String muscleRole) {}

    public record EquipmentLink(
            @NotNull @Positive Long equipmentId,
            @NotNull Boolean required,
            @Positive @Max(1000) Integer requiredQuantity) {}
}
