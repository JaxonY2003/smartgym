package com.jaxon.smart_gym.admin.internal.dto.request;

import java.math.BigDecimal;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

public record CreateCatalogItemRequest(
        @NotBlank @Size(max = 128) String name,
        @Size(max = 64) String code,
        @Size(max = 32) String difficulty,
        @PositiveOrZero @Max(3600) Integer defaultRestSeconds,
        @Size(max = 64) String category,
        @Size(max = 1000) String description,
        @Valid FoodNutrition nutrition) {

    public record FoodNutrition(
            @NotNull @PositiveOrZero @Digits(integer = 8, fraction = 2) BigDecimal calories,
            @NotNull @PositiveOrZero @Digits(integer = 8, fraction = 2) BigDecimal proteinG,
            @NotNull @PositiveOrZero @Digits(integer = 8, fraction = 2) BigDecimal carbohydrateG,
            @NotNull @PositiveOrZero @Digits(integer = 8, fraction = 2) BigDecimal fatG,
            @NotNull @Size(max = 100) List<@NotNull @Positive Long> allergenIds) {
    }
}
