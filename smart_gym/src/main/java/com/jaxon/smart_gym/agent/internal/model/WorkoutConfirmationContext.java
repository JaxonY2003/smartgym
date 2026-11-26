package com.jaxon.smart_gym.agent.internal.model;

import java.util.List;
import java.util.Objects;

import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;

public record WorkoutConfirmationContext(
        HealthCoachContext healthContext,
        String medicalNotice,
        List<Problem> problems) {

    public WorkoutConfirmationContext {
        Objects.requireNonNull(
                healthContext,
                "healthContext 不能为空");

        problems = List.copyOf(
                Objects.requireNonNull(
                        problems,
                        "problems 不能为空"));
    }

    public record Problem(
            String code,
            String message) {

        public Problem {
            Objects.requireNonNull(code, "code 不能为空");
            Objects.requireNonNull(message, "message 不能为空");
        }
    }
}
