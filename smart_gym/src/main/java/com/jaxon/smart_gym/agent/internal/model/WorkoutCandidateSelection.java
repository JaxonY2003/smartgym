package com.jaxon.smart_gym.agent.internal.model;

import java.util.List;
import java.util.Objects;

/** 候选准备的业务结果。非 READY 状态不能继续调用计划生成模型。 */
public record WorkoutCandidateSelection(
        Status status,
        List<WorkoutExerciseCandidate> candidates,
        List<ExcludedExercise> excluded,
        String message) {

    public WorkoutCandidateSelection {
        Objects.requireNonNull(status, "status 不能为空");
        candidates = List.copyOf(candidates);
        excluded = List.copyOf(excluded);
    }

    public enum Status {
        READY,
        NEEDS_CLARIFICATION,
        NO_CANDIDATES,
        REQUIRES_REVIEW
    }

    /** 每个被排除的动作保留首个失败原因，供步骤记录和排查使用。 */
    public record ExcludedExercise(Long exerciseId, String reasonCode, String reason) {
    }
}
