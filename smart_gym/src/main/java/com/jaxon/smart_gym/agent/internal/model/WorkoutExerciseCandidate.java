package com.jaxon.smart_gym.agent.internal.model;

import java.util.List;
import java.util.Objects;

/** 服务端从真实动作库筛选出的只读快照；生成器和校验器必须复用同一份候选。 */
public record WorkoutExerciseCandidate(
        Long exerciseId,
        String name,
        String difficulty,
        List<String> primaryMuscles,
        Integer defaultRestSeconds,
        List<EquipmentRequirement> requiredEquipment,
        List<String> contraindications) {

    public WorkoutExerciseCandidate {
        if (exerciseId == null || exerciseId <= 0 || name == null || name.isBlank()) {
            throw new IllegalArgumentException("候选动作必须包含真实 ID 和名称");
        }
        Objects.requireNonNull(difficulty, "difficulty 不能为空");
        Objects.requireNonNull(defaultRestSeconds, "defaultRestSeconds 不能为空");
        primaryMuscles = List.copyOf(primaryMuscles);
        requiredEquipment = List.copyOf(requiredEquipment);
        contraindications = List.copyOf(contraindications);
    }

    /** 只包含必需的实体器械；BODYWEIGHT 标记不占用用户器械库存。 */
    public record EquipmentRequirement(Long equipmentId, Integer requiredQuantity) {
        public EquipmentRequirement {
            if (equipmentId == null || equipmentId <= 0
                    || requiredQuantity == null || requiredQuantity <= 0) {
                throw new IllegalArgumentException("器械 ID 和需求数量必须大于 0");
            }
        }
    }
}
