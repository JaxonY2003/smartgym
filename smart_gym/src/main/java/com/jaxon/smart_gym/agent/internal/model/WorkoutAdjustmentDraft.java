package com.jaxon.smart_gym.agent.internal.model;

import java.util.List;

import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest;

public record WorkoutAdjustmentDraft(
        WorkoutPlanCreateRequest workoutPlan,
        List<String> warnings,
        List<String> assumptions,
        Adjustment adjustment) {

    public WorkoutPlanDraft asTrainingDraft() {
        return new WorkoutPlanDraft(workoutPlan, warnings, assumptions);
    }

    public record Adjustment(
            long sessionId,
            long feedbackId,
            long basePlanId,
            int basePlanVersion,
            long baseDayId,
            List<Change> changes) {
    }

    public record Change(
            long planExerciseId,
            long exerciseId,
            String exerciseName,
            int beforeSets,
            int afterSets,
            int beforeRestSeconds,
            int afterRestSeconds,
            int completedSets,
            List<SetSample> history) {

        public Change {
            history = history == null ? List.of() : List.copyOf(history);
        }
    }

    public record SetSample(long sessionId, int completedSets) {
    }
}
