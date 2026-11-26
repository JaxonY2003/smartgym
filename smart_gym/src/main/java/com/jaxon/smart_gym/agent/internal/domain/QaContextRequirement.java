package com.jaxon.smart_gym.agent.internal.domain;

/**
 * 问答需要额外读取的数据类型。
 *
 * 在问答流程中，它决定工具白名单，
 * 不直接触发健康上下文预加载。
 */
public enum QaContextRequirement {

    NONE(false, false),

    USER_DATA(true, false),

    RECENT_WORKOUTS(false, true),

    USER_DATA_AND_RECENT_WORKOUTS(true, true);

    private final boolean healthContextRequired;

    private final boolean recentWorkoutToolAllowed;

    QaContextRequirement(
            boolean healthContextRequired,
            boolean recentWorkoutToolAllowed) {

        this.healthContextRequired = healthContextRequired;
        this.recentWorkoutToolAllowed = recentWorkoutToolAllowed;
    }

    /**
     * 保留现有接口，表达是否需要档案数据。
     * 问答编排器不再据此提前加载资料。
     */
    public boolean requiresHealthContext() {
        return healthContextRequired;
    }

    public boolean allowsFitnessProfileTool() {
        return healthContextRequired;
    }

    public boolean allowsRecentWorkoutTool() {
        return recentWorkoutToolAllowed;
    }

    public boolean allowsAnyTool() {
        return allowsFitnessProfileTool()
                || allowsRecentWorkoutTool();
    }
}