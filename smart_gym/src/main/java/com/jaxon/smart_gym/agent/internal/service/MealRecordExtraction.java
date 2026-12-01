package com.jaxon.smart_gym.agent.internal.service;

import java.math.BigDecimal;
import java.util.List;

public record MealRecordExtraction(
        String mealType,
        String dateText,
        String timeText,
        List<Item> items,
        Boolean startNewMeal) {

    public MealRecordExtraction(String mealType, String dateText, String timeText, List<Item> items) {
        this(mealType, dateText, timeText, items, false);
    }

    public record Item(
            String foodName,
            BigDecimal amount,
            String unit) {
    }

}
