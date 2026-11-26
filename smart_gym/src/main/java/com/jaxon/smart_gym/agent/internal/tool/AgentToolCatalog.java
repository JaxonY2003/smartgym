package com.jaxon.smart_gym.agent.internal.tool;

public final class AgentToolCatalog {

    public static final String RECENT_WORKOUTS = "getRecentCompletedWorkouts";

    public static final String FITNESS_PROFILE = "getMyFitnessProfile";

    private AgentToolCatalog() {
    }

    public static String runningSummary(
            String toolName) {

        if (RECENT_WORKOUTS.equals(toolName)) {
            return "正在查询近期训练记录";
        }

        if (FITNESS_PROFILE.equals(toolName)) {
            return "正在读取健康档案与训练目标";
        }

        return "正在查询个人数据";
    }

    public static String failureSummary(
            String toolName) {

        if (RECENT_WORKOUTS.equals(toolName)) {
            return "查询训练记录失败，请稍后重试";
        }

        if (FITNESS_PROFILE.equals(toolName)) {
            return "读取健康档案失败，请稍后重试";
        }

        return "读取个人数据失败，请稍后重试";
    }

}
