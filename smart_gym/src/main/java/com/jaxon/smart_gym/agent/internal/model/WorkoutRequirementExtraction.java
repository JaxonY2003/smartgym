package com.jaxon.smart_gym.agent.internal.model;

public record WorkoutRequirementExtraction(
        WorkoutRequirementPatch current,
        WorkoutRequirementPatch history) {

}
