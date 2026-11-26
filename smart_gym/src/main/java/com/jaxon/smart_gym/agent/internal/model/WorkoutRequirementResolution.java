package com.jaxon.smart_gym.agent.internal.model;

import java.util.List;
import java.util.Objects;

public record WorkoutRequirementResolution(
        boolean ready,
        WorkoutPlanRequirements requirements,
        List<String> missingFields,
        String clarificationQuestion,
        List<String> assumptions) {

    public WorkoutRequirementResolution {
        missingFields = List.copyOf(
                Objects.requireNonNull(missingFields));
        assumptions = List.copyOf(
                Objects.requireNonNull(assumptions));

        if (ready) {
            if (requirements == null
                    || !missingFields.isEmpty()
                    || clarificationQuestion != null) {
                throw new IllegalArgumentException(
                        "ready=true 时的结果字段不一致");
            }
        } else {
            if (requirements != null
                    || missingFields.isEmpty()
                    || clarificationQuestion == null
                    || clarificationQuestion.isBlank()) {
                throw new IllegalArgumentException(
                        "ready=false 时的结果字段不一致");
            }
        }
    }

    public static WorkoutRequirementResolution ready(
            WorkoutPlanRequirements requirements,
            List<String> assumptions) {

        return new WorkoutRequirementResolution(
                true, requirements, List.of(), null, assumptions);
    }

    public static WorkoutRequirementResolution clarify(
            List<String> missingFields,
            String question,
            List<String> assumptions) {

        return new WorkoutRequirementResolution(
                false, null, missingFields, question, assumptions);
    }

}
