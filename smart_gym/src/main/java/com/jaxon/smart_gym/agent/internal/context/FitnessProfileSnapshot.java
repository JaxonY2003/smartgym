package com.jaxon.smart_gym.agent.internal.context;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext.EquipmentSnapshot;
import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext.HealthConstraintSnapshot;

/**
 * 查询时读取到的个人健身资料。
 *
 * referenceDate 用于计算年龄和判断健康限制的有效期，
 * 不表示查询到了该日期的历史档案版本。
 */
public record FitnessProfileSnapshot(
        LocalDate referenceDate,

        boolean profileAvailable,

        String gender,

        Integer age,

        BigDecimal heightCm,

        BigDecimal weightKg,

        String weightSource,

        LocalDateTime weightMeasuredAtUtc,

        String trainingExperience,

        Integer weeklyTrainingDays,

        Integer maxSessionMinutes,

        List<String> goals,

        List<HealthConstraintSnapshot> healthConstraints,

        boolean equipmentConfigured,

        List<EquipmentSnapshot> availableEquipment) {

    public FitnessProfileSnapshot {
        Objects.requireNonNull(
                referenceDate,
                "referenceDate must not be null");

        goals = goals == null
                ? List.of()
                : List.copyOf(goals);

        healthConstraints = healthConstraints == null
                ? List.of()
                : List.copyOf(healthConstraints);

        availableEquipment = availableEquipment == null
                ? List.of()
                : List.copyOf(availableEquipment);
    }

}
