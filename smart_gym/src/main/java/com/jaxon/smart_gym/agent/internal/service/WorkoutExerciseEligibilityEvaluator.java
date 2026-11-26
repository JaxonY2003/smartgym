package com.jaxon.smart_gym.agent.internal.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.jaxon.smart_gym.agent.internal.model.WorkoutCandidateSelection.ExcludedExercise;
import com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseCandidate;
import com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseCandidate.EquipmentRequirement;
import com.jaxon.smart_gym.training.internal.entity.Equipment;
import com.jaxon.smart_gym.training.internal.entity.Exercise;
import com.jaxon.smart_gym.training.internal.entity.ExerciseEquipment;
import com.jaxon.smart_gym.training.internal.entity.ExerciseMuscle;
import com.jaxon.smart_gym.training.internal.entity.MuscleGroup;

import lombok.RequiredArgsConstructor;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

@Component
@RequiredArgsConstructor
public class WorkoutExerciseEligibilityEvaluator {

    private static final String ACTIVE = "ACTIVE";
    private static final String BODYWEIGHT = "BODYWEIGHT";

    private static final Map<String, Integer> DIFFICULTY_LEVELS = Map.of(
            "BEGINNER", 1,
            "INTERMEDIATE", 2,
            "ADVANCED", 3);

    private static final Comparator<MuscleGroup> MUSCLE_ORDER = Comparator
            .comparing(
                    MuscleGroup::getSortOrder,
                    Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(MuscleGroup::getId);

    private final JsonMapper jsonMapper;

    public Evaluation evaluate(
            Exercise exercise,
            int experience,
            boolean bodyweightOnly,
            Map<Long, Integer> stock,
            List<ExerciseEquipment> equipmentLinks,
            Map<Long, Equipment> equipment,
            List<ExerciseMuscle> muscleLinks,
            Map<Long, MuscleGroup> muscles) {
        Objects.requireNonNull(exercise, "exercise 不能为空");

        Long exerciseId = exercise.getId();

        // 按 ID 查询不能预先过滤这两项，否则无法说明动作被拒绝的原因。
        if (!ACTIVE.equals(exercise.getStatus())) {
            return rejected(
                    exerciseId,
                    "EXERCISE_INACTIVE",
                    "动作已停用");
        }

        if (!Boolean.TRUE.equals(exercise.getAgentPlanEligible())) {
            return rejected(
                    exerciseId,
                    "AGENT_PLAN_NOT_ELIGIBLE",
                    "动作尚未审核或已取消 Agent 编排资格");
        }

        if (exercise.getName() == null || exercise.getName().isBlank()) {
            return rejected(
                    exerciseId,
                    "EXERCISE_DATA_INVALID",
                    "动作名称缺失");
        }

        Integer difficulty = difficultyLevel(exercise.getDifficulty());

        if (difficulty == null || difficulty > experience) {
            return rejected(
                    exerciseId,
                    "DIFFICULTY_NOT_ALLOWED",
                    "动作难度未维护或超过当前训练经验");
        }

        List<MuscleGroup> primaryMuscles = primaryMuscles(muscleLinks, muscles);

        if (primaryMuscles.isEmpty()) {
            return rejected(
                    exerciseId,
                    "PRIMARY_MUSCLE_MISSING",
                    "主要肌群关系缺失、肌群停用或名称未维护");
        }

        if (exercise.getDefaultRestSeconds() == null
                || exercise.getDefaultRestSeconds() < 0) {
            return rejected(
                    exerciseId,
                    "REST_RULE_INVALID",
                    "默认休息时间未维护或不合法");
        }

        EquipmentCheck equipmentCheck = checkEquipment(equipmentLinks, equipment, stock, bodyweightOnly);

        if (equipmentCheck.failure() != null) {
            return rejected(
                    exerciseId,
                    "EQUIPMENT_NOT_USABLE",
                    equipmentCheck.failure());
        }

        List<String> contraindications = parseContraindications(exercise.getContraindicationsJson());

        if (contraindications == null) {
            return rejected(
                    exerciseId,
                    "CONTRAINDICATION_DATA_INVALID",
                    "禁忌信息必须明确维护为字符串数组，无禁忌时使用 []");
        }

        WorkoutExerciseCandidate candidate = new WorkoutExerciseCandidate(
                exerciseId,
                exercise.getName(),
                exercise.getDifficulty(),
                primaryMuscles.stream().map(MuscleGroup::getName).toList(),
                exercise.getDefaultRestSeconds(),
                equipmentCheck.requirements(),
                contraindications);

        return new Evaluation(
                candidate,
                primaryMuscles.getFirst().getId(),
                difficulty,
                null);
    }

    public static Integer difficultyLevel(String difficulty) {
        return difficulty == null ? null : DIFFICULTY_LEVELS.get(difficulty);
    }

    private List<MuscleGroup> primaryMuscles(
            List<ExerciseMuscle> links,
            Map<Long, MuscleGroup> muscles) {

        if (links == null || links.isEmpty()) {
            return List.of();
        }

        List<MuscleGroup> result = new ArrayList<>();

        for (ExerciseMuscle link : links) {
            MuscleGroup muscle = link.getMuscleGroupId() == null
                    ? null
                    : muscles.get(link.getMuscleGroupId());

            if (muscle == null
                    || !ACTIVE.equals(muscle.getStatus())
                    || muscle.getName() == null
                    || muscle.getName().isBlank()) {
                return List.of();
            }

            result.add(muscle);
        }

        return result.stream()
                .distinct()
                .sorted(MUSCLE_ORDER)
                .toList();
    }

    private EquipmentCheck checkEquipment(
            List<ExerciseEquipment> links,
            Map<Long, Equipment> equipment,
            Map<Long, Integer> stock,
            boolean bodyweightOnly) {

        List<EquipmentRequirement> requirements = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        boolean hashRequiredLink = false;

        for (ExerciseEquipment link : links) {
            if (link.getRequired() == null) {
                return EquipmentCheck.failed("器械关系为说明是否必需");
            }

            // 可选器械不影响动作的基本可执行资格。
            if (!link.getRequired()) {
                continue;
            }

            hashRequiredLink = true;

            Equipment item = link.getEquipmentId() == null
                    ? null
                    : equipment.get(link.getEquipmentId());
            if (item == null
                    || !ACTIVE.equals(item.getStatus())
                    || item.getCategory() == null
                    || item.getCategory().isBlank()
                    || !seen.add(link.getEquipmentId())) {

                return EquipmentCheck.failed(
                        "必需器械不存在、已停用、分类缺失或关系重复");
            }

            // BODYWEIGHT 是明确的徒手声明，不消耗实体器械数量。
            if (BODYWEIGHT.equals(item.getCategory())) {
                continue;
            }

            if (bodyweightOnly) {
                return EquipmentCheck.failed(
                        "本次仅限徒手，动作需要实体器械");
            }

            Integer needed = link.getRequiredQuantity();

            if (needed == null || needed <= 0) {
                return EquipmentCheck.failed(
                        "必需实体器械数量尚未维护或不合法：" + item.getName());
            }

            int available = stock.getOrDefault(item.getId(), 0);

            if (available < needed) {
                return EquipmentCheck.failed(
                        "可用器械数量不足：" + item.getName()
                                + "，需要 " + needed
                                + "，可用 " + available);
            }

            requirements.add(new EquipmentRequirement(item.getId(), needed));
        }

        if (!hashRequiredLink) {
            return EquipmentCheck.failed(
                    "缺少必需器械声明，徒手动作也必须显式关联 BODYWEIGHT");
        }

        requirements.sort(
                Comparator.comparing(EquipmentRequirement::equipmentId));

        return new EquipmentCheck(requirements, null);
    }

    private List<String> parseContraindications(String json) {
        if (json == null || json.isBlank())
            return null;

        try {
            Object parsed = jsonMapper.readerFor(Object.class)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readValue(json);

            if (!(parsed instanceof List<?> values)) {
                return null;
            }
            List<String> result = new ArrayList<>();

            for (Object value : values) {
                if (!(value instanceof String text) || text.isBlank()) {
                    return null;
                }
                result.add(text);
            }

            return result;
        } catch (JacksonException exception) {
            return null;
        }
    }

    private Evaluation rejected(
            Long exerciseId,
            String reasonCode,
            String reason) {
        return new Evaluation(
                null,
                null,
                0,
                new ExcludedExercise(exerciseId, reasonCode, reason));
    }

    public record Evaluation(
            WorkoutExerciseCandidate candidate,
            Long primaryMuscleGroupId,
            int difficulty,
            ExcludedExercise rejection) {

        public boolean eligible() {
            return rejection == null;
        }
    }

    private record EquipmentCheck(
            List<EquipmentRequirement> requirements,
            String failure) {

        private static EquipmentCheck failed(String message) {
            return new EquipmentCheck(List.of(), message);
        }
    }

}
