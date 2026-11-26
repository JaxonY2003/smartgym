package com.jaxon.smart_gym.nutrition.internal.dto.response;

import java.time.OffsetDateTime;
import java.util.List;

public record MealRecordDraft(
        OffsetDateTime eatenAt,
        String mealType,
        List<MealRecordResponse.ItemResponse> items,
        MealRecordResponse.NutritionResponse totalNutrition) {

}
