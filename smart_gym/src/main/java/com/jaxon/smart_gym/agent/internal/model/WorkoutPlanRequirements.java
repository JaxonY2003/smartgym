package com.jaxon.smart_gym.agent.internal.model;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/**
 * 本次生成训练计划时，已经确定的需求。
 *
 * 由服务端根据用户输入、会话上下文和健康档案组装。
 */
public record WorkoutPlanRequirements(

        String goal,
        LocalDate startsOn,
        LocalDate endsOn,
        Integer durationWeeks,
        Integer trainingDaysPerWeek,
        Integer maxSessionMinutes,
        List<Integer> trainingWeekdays,
        EquipmentScope equipmentScope) {

    public WorkoutPlanRequirements {
        Objects.requireNonNull(goal, "goal 不能为空");
        Objects.requireNonNull(startsOn, "startsOn 不能为空");
        Objects.requireNonNull(endsOn, "endsOn 不能为空");
        Objects.requireNonNull(durationWeeks, "durationWeeks 不能为空");
        Objects.requireNonNull(
                trainingDaysPerWeek,
                "trainingDaysPerWeek 不能为空");
        Objects.requireNonNull(
                maxSessionMinutes,
                "maxSessionMinutes 不能为空");
        Objects.requireNonNull(
                equipmentScope,
                "equipmentScope 不能为空");

        trainingWeekdays = List.copyOf(
                Objects.requireNonNull(
                        trainingWeekdays,
                        "trainingWeekdays 不能为空，未指定时请使用空列表"));
    }

    public enum EquipmentScope {
        PROFILE,
        BODYWEIGHT_ONLY
    }

}
