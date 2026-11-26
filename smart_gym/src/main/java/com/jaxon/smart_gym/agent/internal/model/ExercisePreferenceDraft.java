package com.jaxon.smart_gym.agent.internal.model;

public record ExercisePreferenceDraft(
        long exerciseId,
        String exerciseName) {

    public ExercisePreferenceDraft {
        if (exerciseId <= 0 || exerciseName == null || exerciseName.isBlank()) {
            throw new IllegalArgumentException("偏好草稿需要有效的动作 ID 和名称");
        }
    }
}
