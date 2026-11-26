package com.jaxon.smart_gym.nutrition.internal.dto.response;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import com.jaxon.smart_gym.nutrition.internal.dto.response.MealPlanResponse.EstimatedNutrition;

/** Server-calculated snapshot shown to the user before creating a meal plan. */
public record MealPlanDraft(
        String name, LocalDate date, String goal, List<Meal> meals,
        EstimatedNutrition totalNutrition) {

    public record Meal(String mealType, LocalTime time, List<Item> items,
            EstimatedNutrition estimatedNutrition) {}

    public record Item(Long foodId, String foodNameSnapshot, BigDecimal amount, String unit,
            EstimatedNutrition estimatedNutrition) {}
}
