package com.jaxon.smart_gym.agent.internal.model;

import java.util.List;

import com.jaxon.smart_gym.nutrition.internal.dto.response.MealPlanDraft;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest;

/** Both previews are stored in one Run and decided together. */
public record WorkoutAndMealPlanDraft(WorkoutPlanCreateRequest workoutPlan, MealPlanDraft mealPlan,
        WorkoutMealLink workoutMealLink, List<String> warnings, List<String> assumptions) {

    public WorkoutAndMealPlanDraft(WorkoutPlanDraft workout, MealPlanDraft meal, WorkoutMealLink link) {
        this(workout.workoutPlan(), meal, link, workout.warnings(), workout.assumptions());
    }

    public WorkoutPlanDraft trainingDraft() {
        return new WorkoutPlanDraft(workoutPlan, warnings, assumptions);
    }
}
