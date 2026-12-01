package com.jaxon.smart_gym.agent.internal.model;

public record WorkoutRevisionTask(
        long planId,
        int planVersion,
        Integer fromDayOfWeek,
        Integer toDayOfWeek) {

    public WorkoutRevisionTask {
        if (planId <= 0 || planVersion <= 0) {
            throw new IllegalArgumentException("修订计划引用不合法");
        }

        validateWeekday(fromDayOfWeek);
        validateWeekday(toDayOfWeek);
    }

    private static void validateWeekday(Integer weekday) {
        if (weekday != null && (weekday < 1 || weekday > 7)) {
            throw new IllegalArgumentException("星期必须为 1～7");
        }
    }

}
