package com.jaxon.smart_gym.agent.internal.service;

import java.math.BigDecimal;
import java.util.List;

public record MealRecordExtraction(
        String mealType,
        String dateText,
        String timeText,
        List<Item> items) {

    public record Item(
            String foodName,
            BigDecimal amount,
            String unit) {
    }

}
