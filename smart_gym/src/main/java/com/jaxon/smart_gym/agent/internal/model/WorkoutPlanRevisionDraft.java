package com.jaxon.smart_gym.agent.internal.model;

import java.util.List;

import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest;

public record WorkoutPlanRevisionDraft(
        WorkoutPlanCreateRequest workoutPlan,
        List<String> warnings,
        List<String> assumptions,
        Revision revision) {

    public WorkoutPlanRevisionDraft {
        warnings = List.copyOf(warnings);
        assumptions = List.copyOf(assumptions);
    }

    public WorkoutPlanDraft asTrainingDraft() {
        return new WorkoutPlanDraft(
                workoutPlan,
                warnings,
                assumptions);
    }

    public enum SaveMode { UPDATE_DRAFT, CREATE_REVISION }

    public record Revision(
            long basePlanId,
            int basePlanVersion,
            long baseDayId,
            int beforeDayOfWeek,
            int afterDayOfWeek,
            SaveMode saveMode) {
        public Revision(long basePlanId, int basePlanVersion, long baseDayId, int beforeDayOfWeek, int afterDayOfWeek) {
            this(basePlanId,basePlanVersion,baseDayId,beforeDayOfWeek,afterDayOfWeek,null);
        }
        public SaveMode effectiveSaveMode() { return saveMode == null ? SaveMode.CREATE_REVISION : saveMode; }
    }
}
