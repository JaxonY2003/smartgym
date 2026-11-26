package com.jaxon.smart_gym.agent.internal.model;

import java.time.LocalDate;

import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest;
import com.jaxon.smart_gym.workout.internal.dto.response.WorkoutPlanResponse;

/** The scheduled workout for the meal date, calculated from a validated training draft. */
public record WorkoutMealLink(LocalDate date, DayType dayType, Integer estimatedMinutes) {

    public enum DayType { TRAINING_DAY, REST_DAY, OUTSIDE_PLAN }

    public static WorkoutMealLink forDate(WorkoutPlanCreateRequest plan, LocalDate date) {
        if (date.isBefore(plan.startsOn()) || date.isAfter(plan.endsOn())) {
            return new WorkoutMealLink(date, DayType.OUTSIDE_PLAN, null);
        }
        int weekday = date.getDayOfWeek().getValue();
        return plan.days().stream()
                .filter(day -> day.dayOfWeek() == weekday)
                .findFirst()
                .map(day -> new WorkoutMealLink(date, DayType.TRAINING_DAY, day.estimatedMinutes()))
                .orElseGet(() -> new WorkoutMealLink(date, DayType.REST_DAY, null));
    }

    public static WorkoutMealLink forActivePlan(WorkoutPlanResponse plan, LocalDate date) {
        int weekday = date.getDayOfWeek().getValue();
        return plan.days().stream()
                .filter(day -> Integer.valueOf(weekday).equals(day.dayOfWeek()))
                .findFirst()
                .map(day -> new WorkoutMealLink(date, DayType.TRAINING_DAY, day.estimatedMinutes()))
                .orElseGet(() -> new WorkoutMealLink(date, DayType.REST_DAY, null));
    }

}
