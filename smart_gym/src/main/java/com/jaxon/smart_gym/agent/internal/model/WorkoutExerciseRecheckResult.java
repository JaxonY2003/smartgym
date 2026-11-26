package com.jaxon.smart_gym.agent.internal.model;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import com.jaxon.smart_gym.agent.internal.model.WorkoutCandidateSelection.ExcludedExercise;

public record WorkoutExerciseRecheckResult(
        Status status,
        List<Long> requestedExerciseIds,
        List<WorkoutExerciseCandidate> candidates,
        List<ExcludedExercise> excluded,
        String message) {

    public WorkoutExerciseRecheckResult {
        Objects.requireNonNull(status, "status 不能为空");
        Objects.requireNonNull(message, "message 不能为空");

        requestedExerciseIds = List.copyOf(requestedExerciseIds);
        candidates = List.copyOf(candidates);
        excluded = List.copyOf(excluded);

        Set<Long> requested = new HashSet<>(requestedExerciseIds);

        if (requested.isEmpty()
                || requested.size() != requestedExerciseIds.size()
                || requested.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new IllegalArgumentException(
                    "requestedExerciseIds 必须非空、去重且全部大于 0");
        }

        // 每个请求 ID 必须且只能出现在一个结果分组中
        Set<Long> resolved = new HashSet<>();

        for (WorkoutExerciseCandidate candidate : candidates) {
            addResolved(requested, resolved, candidate.exerciseId());
        }

        for (ExcludedExercise rejection : excluded) {
            addResolved(requested, resolved, rejection.exerciseId());
        }

        if (!resolved.equals(requested)) {
            throw new IllegalArgumentException("复核结果遗漏了请求动作");
        }

        if ((status == Status.ALL_ELIGIBLE) != excluded.isEmpty()) {
            throw new IllegalArgumentException(
                    "只有全部动作合格且没有排除项时，才能返回 ALL_ELIGIBLE");
        }

        if (status == Status.CONTEXT_NOT_READY && !candidates.isEmpty()) {
            throw new IllegalArgumentException(
                    "用户条件未就绪时，不能返回已合格动作");
        }

    }

    public boolean allEligible() {
        return status == Status.ALL_ELIGIBLE;
    }

    private static void addResolved(
            Set<Long> requested,
            Set<Long> resolved,
            Long exerciseId) {
        if (!requested.contains(exerciseId) || !resolved.add(exerciseId)) {
            throw new IllegalArgumentException(
                    "复核结果包含未请求或重复的动作：" + exerciseId);
        }
    }

    public enum Status {
        ALL_ELIGIBLE,
        CONTEXT_NOT_READY,
        EXERCISES_REJECTED
    }
}
