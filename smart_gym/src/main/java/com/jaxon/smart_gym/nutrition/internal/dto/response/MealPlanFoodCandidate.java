package com.jaxon.smart_gym.nutrition.internal.dto.response;

import java.math.BigDecimal;

public record MealPlanFoodCandidate(
        Long foodId, String name, String category, String unit, BigDecimal servingAmount,
        BigDecimal calories, BigDecimal proteinG, BigDecimal carbohydrateG, BigDecimal fatG) {}
