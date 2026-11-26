package com.jaxon.smart_gym.agent.internal.service;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;
import com.jaxon.smart_gym.agent.internal.model.WorkoutCandidateSelection;
import com.jaxon.smart_gym.agent.internal.model.WorkoutCandidateSelection.ExcludedExercise;
import com.jaxon.smart_gym.agent.internal.model.WorkoutCandidateSelection.Status;
import com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseCandidate;
import com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseRecheckResult;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements.EquipmentScope;
import com.jaxon.smart_gym.profile.internal.service.AvoidedExerciseService;
import com.jaxon.smart_gym.training.internal.entity.Equipment;
import com.jaxon.smart_gym.training.internal.entity.Exercise;
import com.jaxon.smart_gym.training.internal.entity.ExerciseEquipment;
import com.jaxon.smart_gym.training.internal.entity.ExerciseMuscle;
import com.jaxon.smart_gym.training.internal.entity.MuscleGroup;
import com.jaxon.smart_gym.training.internal.mapper.EquipmentMapper;
import com.jaxon.smart_gym.training.internal.mapper.ExerciseEquipmentMapper;
import com.jaxon.smart_gym.training.internal.mapper.ExerciseMapper;
import com.jaxon.smart_gym.training.internal.mapper.ExerciseMuscleMapper;
import com.jaxon.smart_gym.training.internal.mapper.MuscleGroupMapper;

import lombok.RequiredArgsConstructor;

/**
 * 加载真实动作目录，并复用共享资格规则。
 * 生成入口在短只读事务中筛选、排序，最多返回 40 个候选；
 * 按 ID 复核入口加入调用方事务，检查全部指定动作，不排序竞争或截断。
 */
@Service
@RequiredArgsConstructor
public class WorkoutExerciseCandidateLoader {

    static final int MAX_CANDIDATES = 40;
    static final String USER_AVOIDED_EXERCISE = "USER_AVOIDED_EXERCISE";
    private static final String ACTIVE = "ACTIVE";
    private static final String BODYWEIGHT = "BODYWEIGHT";
    private final ExerciseMapper exerciseMapper;
    private final ExerciseEquipmentMapper exerciseEquipmentMapper;
    private final EquipmentMapper equipmentMapper;
    private final ExerciseMuscleMapper exerciseMuscleMapper;
    private final MuscleGroupMapper muscleGroupMapper;
    private final WorkoutExerciseEligibilityEvaluator eligibilityEvaluator;
    private final AvoidedExerciseService avoidedExercises;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public WorkoutCandidateSelection load(
            HealthCoachContext context,
            WorkoutPlanRequirements requirements) {

        Prepared prepared = prepare(context, requirements);

        if (!prepared.ready()) {
            return unavailable(prepared.status(), prepared.message());
        }

        List<Exercise> exercises = exerciseMapper.selectList(
                new LambdaQueryWrapper<Exercise>()
                        .eq(Exercise::getStatus, ACTIVE)
                        .eq(Exercise::getAgentPlanEligible, true)
                        .orderByAsc(Exercise::getId));

        if (exercises.isEmpty()) {
            return unavailable(Status.NO_CANDIDATES, "动作库中暂时没有已审核可用于训练计划的有效动作。");
        }
        List<Long> ids = exercises.stream().map(Exercise::getId).toList();

        Catalog catalog = loadCatalog(ids, prepared.stock().keySet());
        Map<Long, Integer> stock = usableStock(prepared, catalog);

        Set<Long> recent = context.recentExerciseIds() == null
                ? Set.of()
                : new HashSet<>(context.recentExerciseIds());

        Set<Long> avoidedIds = avoidedExercises.listAvoidedExerciseIds(context.userId());
        boolean excludedByPreference = false;

        List<SelectionEntry> accepted = new ArrayList<>();
        List<ExcludedExercise> excluded = new ArrayList<>();

        for (Exercise exercise : exercises) {
            var evaluation = evaluate(exercise, prepared, catalog, stock);

            if (!evaluation.eligible()) {
                excluded.add(evaluation.rejection());
                continue;
            }

            if (avoidedIds.contains(exercise.getId())) {
                excluded.add(avoidedExercise(exercise.getId()));
                excludedByPreference = true;
                continue;
            }

            accepted.add(new SelectionEntry(
                    evaluation.candidate(),
                    evaluation.primaryMuscleGroupId(),
                    recent.contains(exercise.getId()),
                    evaluation.difficulty()));
        }

        // 保留原有的生成排序与肌群轮选。
        accepted.sort(
                Comparator.comparing(SelectionEntry::recent)
                        .thenComparingInt(SelectionEntry::difficulty)
                        .thenComparing(
                                entry -> entry.candidate().exerciseId()));

        List<WorkoutExerciseCandidate> selected = selectWithMuscleCoverage(accepted);

        return new WorkoutCandidateSelection(
                selected.isEmpty() ? Status.NO_CANDIDATES : Status.READY,
                selected,
                excluded,
                selected.isEmpty()
                        ? "没有符合本次器械、经验和目录规则的动作，请补充器械或维护动作库。"
                        : "动作候选已准备完成。");
    }

    /**
     * 检查指定的全部动作，不进行候选数量截断或排序竞争。
     *
     * 必须通过 Spring Bean 调用，并加入调用方已有事务。
     *
     * 本方法读取的是调用方事务可见的目录数据；
     * 用户条件加载和公共目录并发协议在后续确认接线阶段补齐。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public WorkoutExerciseRecheckResult recheckByIds(
            HealthCoachContext context,
            WorkoutPlanRequirements requirements,
            Collection<Long> requestedExerciseIds) {

        List<Long> ids = normalizeIds(requestedExerciseIds);
        Prepared prepared = prepare(context, requirements);

        if (!prepared.ready()) {
            List<ExcludedExercise> excluded = ids.stream()
                    .map(id -> new ExcludedExercise(
                            id,
                            "CONTEXT_" + prepared.status().name(),
                            prepared.message()))
                    .toList();

            return new WorkoutExerciseRecheckResult(
                    WorkoutExerciseRecheckResult.Status.CONTEXT_NOT_READY,
                    ids,
                    List.of(),
                    excluded,
                    prepared.message());
        }

        /*
         * 这里不能添加 ACTIVE / agentPlanEligible 条件。
         *
         * 要把仍然存在但已停用、已取消审核的动作读出来，
         * 再交给共享规则返回明确原因。
         */
        Map<Long, Exercise> exercisesById = exerciseMapper
                .selectByIds(ids).stream().collect(Collectors.toMap(Exercise::getId, Function.identity()));

        Catalog catalog = loadCatalog(ids, prepared.stock().keySet());
        Map<Long, Integer> stock = usableStock(prepared, catalog);

        Set<Long> avoidedIds = avoidedExercises.listAvoidedExerciseIds(context.userId());
        List<WorkoutExerciseCandidate> candidates = new ArrayList<>();
        List<ExcludedExercise> excluded = new ArrayList<>();

        for (Long id : ids) {
            Exercise exercise = exercisesById.get(id);

            if (exercise == null) {
                excluded.add(new ExcludedExercise(
                        id,
                        "EXERCISE_NOT_FOUND",
                        "动作不存在或已删除"));
                continue;
            }

            var evaluation = evaluate(exercise, prepared, catalog, stock);

            if (!evaluation.eligible()) {
                excluded.add(evaluation.rejection());
            } else if (avoidedIds.contains(id)) {
                excluded.add(avoidedExercise(id));
            } else {
                candidates.add(evaluation.candidate());
            }
        }

        boolean allEligible = excluded.isEmpty();

        return new WorkoutExerciseRecheckResult(
                allEligible
                        ? WorkoutExerciseRecheckResult.Status.ALL_ELIGIBLE
                        : WorkoutExerciseRecheckResult.Status.EXERCISES_REJECTED,
                ids,
                candidates,
                excluded,
                allEligible
                        ? "全部指定动作通过资格复核。"
                        : "部分指定动作已不符合资格，请检查排除原因。");
    }

    private Map<Long, Integer> availableStock(HealthCoachContext context, boolean bodyweightOnly) {
        Map<Long, Integer> stock = new HashMap<>();
        if (bodyweightOnly) {
            return stock;
        }
        if (context.availableEquipment() == null) {
            throw new IllegalArgumentException("已配置器械的上下文必须提供 availableEquipment，徒手配置使用空列表");
        }
        for (var item : context.availableEquipment()) {
            if (item == null || item.equipmentId() == null || item.equipmentId() <= 0
                    || item.quantity() == null || item.quantity() <= 0) {
                throw new IllegalArgumentException("用户器械快照必须包含有效的器械 ID 和实际数量");
            }
            if (stock.putIfAbsent(item.equipmentId(), item.quantity()) != null) {
                throw new IllegalArgumentException("用户器械快照出现重复器械 ID，不能累加或覆盖数量");
            }
        }
        return stock;
    }

    private static ExcludedExercise avoidedExercise(long exerciseId) {
        return new ExcludedExercise(
                exerciseId, USER_AVOIDED_EXERCISE, "已列入你的长期避开动作");
    }

    private List<WorkoutExerciseCandidate> selectWithMuscleCoverage(List<SelectionEntry> entries) {
        List<WorkoutExerciseCandidate> result = new ArrayList<>();
        for (boolean recent : List.of(false, true)) {
            Map<Long, ArrayDeque<WorkoutExerciseCandidate>> groups = new LinkedHashMap<>();
            for (var entry : entries) {
                if (entry.recent() == recent) {
                    groups.computeIfAbsent(entry.primaryMuscleGroupId(), ignored -> new ArrayDeque<>())
                            .add(entry.candidate());
                }
            }
            boolean added;
            do {
                added = false;
                for (var group : groups.values()) {
                    if (result.size() == MAX_CANDIDATES) {
                        return result;
                    }
                    if (!group.isEmpty()) {
                        result.add(group.removeFirst());
                        added = true;
                    }
                }
            } while (added);
        }
        return result;
    }

    private boolean isPhysicalAndActive(Equipment item) {
        return item != null && ACTIVE.equals(item.getStatus()) && item.getCategory() != null
                && !item.getCategory().isBlank() && !BODYWEIGHT.equals(item.getCategory());
    }

    private WorkoutCandidateSelection unavailable(Status status, String message) {
        return new WorkoutCandidateSelection(status, List.of(), List.of(), message);
    }

    private record SelectionEntry(WorkoutExerciseCandidate candidate, Long primaryMuscleGroupId,
            boolean recent, int difficulty) {
    }

    private Prepared prepare(
            HealthCoachContext context,
            WorkoutPlanRequirements requirements) {

        Objects.requireNonNull(context, "context 不能为空");
        Objects.requireNonNull(requirements, "requirements 不能为空");

        if (context.userId() == null || context.userId() <= 0) {
            throw new IllegalArgumentException("context.userId 必须大于 0");
        }

        boolean bodyweightOnly = requirements.equipmentScope() == EquipmentScope.BODYWEIGHT_ONLY;

        if (!bodyweightOnly && !context.equipmentConfigured()) {
            return blocked(
                    Status.NEEDS_CLARIFICATION,
                    "请先配置可用器械及数量，或明确本次只做徒手训练。");
        }

        Integer experience = WorkoutExerciseEligibilityEvaluator.difficultyLevel(
                context.trainingExperience());

        if (experience == null) {
            return blocked(
                    Status.NEEDS_CLARIFICATION,
                    "请先说明训练经验：初学者、有一定经验或进阶训练者。");
        }

        // 沿用首版保守策略，不通过关键词声称完成健康适配。
        if (context.healthConstraints() == null
                || !context.healthConstraints().isEmpty()) {
            return blocked(
                    Status.REQUIRES_REVIEW,
                    "健康限制信息未知或存在限制，当前自动编排需要先人工确认适用动作。");
        }

        return new Prepared(
                Status.READY,
                "用户条件已准备完成。",
                experience,
                bodyweightOnly,
                availableStock(context, bodyweightOnly));
    }

    private Prepared blocked(Status status, String message) {
        return new Prepared(status, message, 0, false, Map.of());
    }

    private Catalog loadCatalog(
            List<Long> exerciseIds,
            Set<Long> stockEquipmentIds) {

        Map<Long, List<ExerciseEquipment>> equipmentLinks = exerciseEquipmentMapper.selectList(
                new LambdaQueryWrapper<ExerciseEquipment>()
                        .in(ExerciseEquipment::getExerciseId, exerciseIds))
                .stream()
                .collect(Collectors.groupingBy(ExerciseEquipment::getExerciseId));

        Set<Long> equipmentIds = equipmentLinks.values()
                .stream()
                .flatMap(Collection::stream)
                .map(ExerciseEquipment::getEquipmentId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        equipmentIds.addAll(stockEquipmentIds);

        Map<Long, Equipment> equipment = equipmentIds.isEmpty()
                ? Map.of()
                : equipmentMapper.selectByIds(equipmentIds)
                        .stream()
                        .collect(Collectors.toMap(
                                Equipment::getId,
                                Function.identity()));

        Map<Long, List<ExerciseMuscle>> muscleLinks = exerciseMuscleMapper.selectList(
                new LambdaQueryWrapper<ExerciseMuscle>()
                        .in(
                                ExerciseMuscle::getExerciseId,
                                exerciseIds)
                        .eq(ExerciseMuscle::getMuscleRole, "PRIMARY"))
                .stream()
                .collect(Collectors.groupingBy(
                        ExerciseMuscle::getExerciseId));

        Set<Long> muscleIds = muscleLinks.values()
                .stream()
                .flatMap(Collection::stream)
                .map(ExerciseMuscle::getMuscleGroupId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        Map<Long, MuscleGroup> muscles = muscleIds.isEmpty()
                ? Map.of()
                : muscleGroupMapper.selectByIds(muscleIds)
                        .stream()
                        .collect(Collectors.toMap(
                                MuscleGroup::getId,
                                Function.identity()));

        return new Catalog(
                equipmentLinks,
                equipment,
                muscleLinks,
                muscles);
    }

    private Map<Long, Integer> usableStock(
            Prepared prepared,
            Catalog catalog) {

        Map<Long, Integer> stock = new HashMap<>(prepared.stock());

        stock.keySet().removeIf(
                id -> !isPhysicalAndActive(catalog.equipment().get(id)));

        return stock;
    }

    private WorkoutExerciseEligibilityEvaluator.Evaluation evaluate(
            Exercise exercise,
            Prepared prepared,
            Catalog catalog,
            Map<Long, Integer> stock) {

        return eligibilityEvaluator.evaluate(
                exercise,
                prepared.experience(),
                prepared.bodyweightOnly(),
                stock,
                catalog.equipmentLinks().getOrDefault(exercise.getId(), List.of()),
                catalog.equipment(),
                catalog.muscleLinks().getOrDefault(exercise.getId(), List.of()),
                catalog.muscles());
    }

    private List<Long> normalizeIds(Collection<Long> requestedExerciseIds) {
        Objects.requireNonNull(
                requestedExerciseIds,
                "requestedExerciseIds 不能为空");

        if (requestedExerciseIds.isEmpty()) {
            throw new IllegalArgumentException(
                    "requestedExerciseIds 不能为空列表");
        }

        // 去重并固定顺序，结果不依赖调用方集合顺序。
        Set<Long> ids = new TreeSet<>();

        for (Long id : requestedExerciseIds) {
            if (id == null || id <= 0) {
                throw new IllegalArgumentException(
                        "动作 ID 必须大于 0");
            }

            ids.add(id);
        }
        return List.copyOf(ids);
    }

    private record Prepared(
            Status status,
            String message,
            int experience,
            boolean bodyweightOnly,
            Map<Long, Integer> stock) {

        private boolean ready() {
            return status == Status.READY;
        }
    }

    private record Catalog(
            Map<Long, List<ExerciseEquipment>> equipmentLinks,
            Map<Long, Equipment> equipment,
            Map<Long, List<ExerciseMuscle>> muscleLinks,
            Map<Long, MuscleGroup> muscles) {
    }
}
