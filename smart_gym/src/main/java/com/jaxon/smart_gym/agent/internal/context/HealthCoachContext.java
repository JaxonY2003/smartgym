package com.jaxon.smart_gym.agent.internal.context;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/*
* Agent 生成计划时使用的用户背景信息
*/
public record HealthCoachContext(
        Long userId,

        LocalDate targetDate,

        String timezone,

        String gender,

        Integer age,

        BigDecimal heightCm,

        BigDecimal weightKg,

        String trainingExperience,

        Integer weeklyTrainingDays,

        Integer maxSessionMinutes,

        List<String> goals,

        List<HealthConstraintSnapshot> healthConstraints,

        boolean equipmentConfigured,

        List<EquipmentSnapshot> availableEquipment,

        List<Long> recentExerciseIds

) {

    public record HealthConstraintSnapshot(
            String type,
            String bodyPart,
            String severity,
            String description) {
    }

    public record EquipmentSnapshot(
            Long equipmentId,
            String equipmentName,
            Integer quantity) {
    }

    public List<Long> availableEquipmentIds() {
        return availableEquipment.stream()
                .map(EquipmentSnapshot::equipmentId)
                .toList();
    }
}
