package com.jaxon.smart_gym.agent.internal.service;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseCandidate;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanDraft;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest.WorkoutPlanDayRequest;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest.WorkoutPlanExerciseRequest;

import jakarta.validation.Validator;

@Component
public class WorkoutPlanDraftValidator {

    private static final Set<String> ALLOWED_GOALS = Set.of(
            "MUSCLE_GAIN",
            "FAT_LOSS",
            "BODY_SHAPING",
            "MAINTENANCE");

    private final Validator beanValidator;

    public WorkoutPlanDraftValidator(Validator beanValidator) {
        this.beanValidator = beanValidator;
    }

    /**
     * 入口一：检查草稿自身是否合法。
     *
     * 检查内容：
     * 1. DTO 上声明的 Bean Validation 约束。
     * 2. 开始日期、计划周数、每周训练天数。
     * 3. 一周训练模板的数量、星期范围和重复情况。
     * 4. 结束日期是否符合开始日期和周数。
     * 5. 训练目标、预计时长、动作必填字段以及目标次数的大小关系。
     */
    public void validateStructure(WorkoutPlanDraft draft) {

        requireDraft(draft != null, "训练计划草稿不能为空");

        // 显式执行 WorkoutPlanDraft 和内部 DTO 上的约束
        validateBeanConstraints(draft);

        WorkoutPlanCreateRequest plan = draft.workoutPlan();

        requireDraft(plan.goal() != null && ALLOWED_GOALS.contains(plan.goal()),
                "训练目标必须为 MUSCLE_GAIN、FAT_LOSS、BODY_SHAPING、MAINTENANCE 之一");
        requireDraft(plan.startsOn() != null, "训练计划缺少开始日期");
        requireDraft(plan.durationWeeks() != null && plan.durationWeeks() > 0, "训练计划周数必须大于 0");
        requireDraft(plan.trainingDaysPerWeek() != null && plan.trainingDaysPerWeek() >= 1
                && plan.trainingDaysPerWeek() <= 7, "每周训练天数必须为 1～7");

        /*
         * days 的非空和非空列表约束，已经由
         * WorkoutPlanCreateRequest 上的 @NotEmpty 检查。
         */
        List<WorkoutPlanDayRequest> days = plan.days();

        requireDraft(days.size() <= 7, "一周训练模板最多包含 7 个训练日");

        requireDraft(plan.trainingDaysPerWeek().intValue() == days.size(), "每周训练天数必须等于训练日数量");

        validateDates(plan);

        Set<Integer> usedWeekdays = new HashSet<>();

        for (int dayIndex = 0; dayIndex < days.size(); dayIndex++) {
            WorkoutPlanDayRequest day = days.get(dayIndex);

            String dayPath = "days[" + dayIndex + "]";

            requireDraft(day != null, dayPath + "训练日不能为空");

            Integer dayOdWeek = day.dayOfWeek();

            requireDraft(dayOdWeek != null && dayOdWeek >= 1 && dayOdWeek <= 7,
                    dayPath + ".dayOfWeek 必须为 1～7");

            requireDraft(usedWeekdays.add(dayOdWeek), "一周训练模板中出现重复的星期：" + dayPath);

            requireDraft(day.estimatedMinutes() != null && day.estimatedMinutes() > 0,
                    dayPath + ".estimatedMinutes 必须大于 0");

            validateExercises(day, dayPath);

        }

    }

    /**
     * 入口二：在结构校验基础上，检查本次生成条件。
     *
     * requirements 和 candidates 必须由服务端准备。
     *
     * 草稿不合法：
     * 抛出 AGENT_OUTPUT_INVALID。
     *
     * 服务端传入的需求或候选集合本身不合法：
     * 抛出 IllegalArgumentException，避免把条件准备错误
     * 误判为模型输出错误。
     */
    /**
     * 在草稿结构校验基础上，
     * 检查草稿是否符合本次训练条件和动作候选范围。
     */
    public void validate(
            WorkoutPlanDraft draft,
            WorkoutPlanRequirements requirements,
            List<WorkoutExerciseCandidate> candidates) {

        /*
         * 先检查服务端准备的输入。
         * 条件或候选集合有问题时，抛出 IllegalArgumentException。
         */
        validateRequirementsInput(requirements);

        Set<Long> allowedExerciseIds = collectAllowedExerciseIds(candidates);

        /*
         * 再检查模型草稿本身。
         * 复用已有的 DTO 约束、日期、星期去重和动作字段校验。
         */
        validateStructure(draft);

        WorkoutPlanCreateRequest plan = draft.workoutPlan();

        // 1. 训练目标必须一致。
        // 使用已通过非空检查的 requirements.goal() 调用 equals。
        requireDraft(
                requirements.goal().equals(plan.goal()),
                "训练目标与本次需求不一致，要求为："
                        + requirements.goal()
                        + "，实际为：" + plan.goal());

        // 2. 开始日期必须一致。
        requireDraft(
                requirements.startsOn().equals(plan.startsOn()),
                "训练计划开始日期与本次需求不一致，要求为："
                        + requirements.startsOn()
                        + "，实际为：" + plan.startsOn());

        // 3. 结束日期必须一致。
        requireDraft(
                requirements.endsOn().equals(plan.endsOn()),
                "训练计划结束日期与本次需求不一致，要求为："
                        + requirements.endsOn()
                        + "，实际为：" + plan.endsOn());

        // 4. 持续周数必须一致。
        requireDraft(
                requirements.durationWeeks().equals(plan.durationWeeks()),
                "训练计划周数与本次需求不一致，要求为："
                        + requirements.durationWeeks()
                        + "，实际为：" + plan.durationWeeks());

        // 5. 每周训练天数必须一致。
        requireDraft(
                requirements.trainingDaysPerWeek()
                        .equals(plan.trainingDaysPerWeek()),
                "每周训练天数与本次需求不一致，要求为："
                        + requirements.trainingDaysPerWeek()
                        + "，实际为：" + plan.trainingDaysPerWeek());

        /*
         * 6. 用户明确指定星期时，检查模型是否完整遵守。
         *
         * validateStructure 已经检查：
         * - 训练日不为空
         * - 星期为 1～7
         * - 星期不重复
         *
         * 这里用 Set 比较，忽略列表顺序。
         */
        if (!requirements.trainingWeekdays().isEmpty()) {
            Set<Integer> expectedWeekdays = new HashSet<>(requirements.trainingWeekdays());

            Set<Integer> actualWeekdays = new HashSet<>();

            for (WorkoutPlanDayRequest day : plan.days()) {
                actualWeekdays.add(day.dayOfWeek());
            }

            requireDraft(
                    expectedWeekdays.equals(actualWeekdays),
                    "训练星期与用户指定的星期不一致，要求为："
                            + requirements.trainingWeekdays()
                            + "，实际为：" + actualWeekdays);
        }

        /*
         * requirements 已通过完整性检查，
         * maxSessionMinutes 此时一定非空且大于 0。
         */
        int maxSessionMinutes = requirements.maxSessionMinutes();

        for (int dayIndex = 0; dayIndex < plan.days().size(); dayIndex++) {

            WorkoutPlanDayRequest day = plan.days().get(dayIndex);

            String dayPath = "days[" + dayIndex + "]";

            // 7. 结构校验已保证预计时长非空且大于 0，这里检查本次时长上限。
            Integer estimatedMinutes = day.estimatedMinutes();

            requireDraft(
                    estimatedMinutes <= maxSessionMinutes,
                    dayPath + ".estimatedMinutes 超过本次时长上限，"
                            + "最多允许：" + maxSessionMinutes
                            + " 分钟，实际为：" + estimatedMinutes
                            + " 分钟");

            // 8. 每个动作都必须来自服务端提供的候选集合。
            for (int exerciseIndex = 0; exerciseIndex < day.exercises().size(); exerciseIndex++) {

                WorkoutPlanExerciseRequest exercise = day.exercises().get(exerciseIndex);

                String exercisePath = dayPath + ".exercises[" + exerciseIndex + "]";

                requireDraft(
                        allowedExerciseIds.contains(exercise.exerciseId()),
                        exercisePath + " 使用了候选集合之外的动作："
                                + exercise.exerciseId());
            }
        }
    }

    /**
     * 模型调用前，检查服务端准备的需求和候选。
     *
     * 输入不合法时抛出 IllegalArgumentException。
     * 此时尚未调用模型，不能归类为模型输出错误。
     */
    public void validateGenerationInputs(
            WorkoutPlanRequirements requirements,
            List<WorkoutExerciseCandidate> candidates) {

        validateRequirementsInput(requirements);
        collectAllowedExerciseIds(candidates);
    }

    /**
     * 执行 DTO 上声明的注解约束。
     *
     * 错误按字段路径排序，返回第一条，保证提示顺序稳定。
     */
    private void validateBeanConstraints(WorkoutPlanDraft draft) {

        var firstViolation = beanValidator.validate(draft)
                .stream()
                .map(violation -> violation.getPropertyPath()
                        + ": "
                        + violation.getMessage())
                .sorted()
                .findFirst();

        if (firstViolation.isPresent()) {
            throw invalidDraft("训练计划草稿字段校验失败："
                    + firstViolation.get());
        }
    }

    /**
     * 检查动作列表中的元素和字段关系。
     *
     * 动作 ID、负重非负等单字段约束，
     * 已经由 DTO 上的注解检查。
     * 共享 DTO 允许部分字段缺省；Agent 草稿必须明确组数、次数和休息时间。
     */
    private void validateExercises(
            WorkoutPlanDayRequest day,
            String dayPath) {
        /*
         * 非空训练日的 exercises 已由 @NotEmpty 检查。
         * 这里额外检查列表中的 null 元素。
         */
        for (int exerciseIndex = 0; exerciseIndex < day.exercises().size(); exerciseIndex++) {
            WorkoutPlanExerciseRequest exercise = day.exercises().get(exerciseIndex);

            String exercisePath = dayPath + ".exercises[" + exerciseIndex + "]";

            requireDraft(exercise != null, exercisePath + " 动作安排不能为空");

            requireDraft(exercise.sets() != null && exercise.sets() > 0,
                    exercisePath + ".sets 必须大于 0");

            Integer min = exercise.targetRepsMin();
            Integer max = exercise.targetRepsMax();

            requireDraft(min != null && min > 0,
                    exercisePath + ".targetRepsMin 必须大于 0");
            requireDraft(max != null && max > 0,
                    exercisePath + ".targetRepsMax 必须大于 0");
            requireDraft(min <= max, exercisePath + " 的目标次数下限不能大于上限");
            requireDraft(exercise.restSeconds() != null && exercise.restSeconds() >= 0,
                    exercisePath + ".restSeconds 必须大于或等于 0");
        }
    }

    /**
     * 检查结束日期。
     *
     * 例如：
     * startsOn = 2026-11-16
     * durationWeeks = 4
     * endsOn 应为 2026-12-13
     */
    private void validateDates(WorkoutPlanCreateRequest plan) {

        LocalDate expectedEndsOn;

        try {
            expectedEndsOn = plan.startsOn()
                    .plusWeeks(plan.durationWeeks())
                    .minusDays(1);
        } catch (DateTimeException | ArithmeticException exception) {
            throw invalidDraft(
                    "训练计划开始日期或持续周数超出有效范围");
        }

        requireDraft(
                expectedEndsOn.equals(plan.endsOn()),
                "训练计划结束日期不正确，应为：" + expectedEndsOn);
    }

    /**
     * 检查服务端准备的需求对象。
     */
    private void validateRequirementsInput(WorkoutPlanRequirements requirements) {

        requireInput(requirements != null, "requirements 不能为空");

        // 1. 训练目标必须已经确定，并且属于允许的取值。
        requireInput(
                requirements.goal() != null
                        && ALLOWED_GOALS.contains(requirements.goal()),
                "requirements.goal 必须为 "
                        + "MUSCLE_GAIN、FAT_LOSS、"
                        + "BODY_SHAPING、MAINTENANCE 之一");

        // 2. 开始日期和结束日期必须已经确定。
        requireInput(
                requirements.startsOn() != null,
                "requirements.startsOn 必须已经确定");

        requireInput(
                requirements.endsOn() != null,
                "requirements.endsOn 必须已经确定");

        // 3. 周数必须大于 0。
        requireInput(requirements.durationWeeks() != null && requirements.durationWeeks() > 0,
                "requirements.durationWeeks 必须大于 0");

        // 4. 每周训练天数必须为 1～7。
        requireInput(
                requirements.trainingDaysPerWeek() != null
                        && requirements.trainingDaysPerWeek() >= 1
                        && requirements.trainingDaysPerWeek() <= 7,
                "requirements.trainingDaysPerWeek 必须为 1～7");

        // 5. 完整条件中的训练时长必须已经确定。
        requireInput(
                requirements.maxSessionMinutes() != null
                        && requirements.maxSessionMinutes() > 0,
                "requirements.maxSessionMinutes 必须已经确定且大于 0");

        // 6. 器械范围必须已经确定。
        requireInput(
                requirements.equipmentScope() != null,
                "requirements.equipmentScope 必须已经确定");

        // 7. 星期列表必须存在。
        // 空列表表示：用户未指定，由后续生成器选择。
        List<Integer> trainingWeekdays = requirements.trainingWeekdays();

        requireInput(
                trainingWeekdays != null,
                "requirements.trainingWeekdays 不能为空，"
                        + "未指定星期时请使用空列表");

        requireInput(
                trainingWeekdays.size() <= 7,
                "requirements.trainingWeekdays 最多包含 7 个星期");

        Set<Integer> usedWeekdays = new HashSet<>();

        for (int index = 0; index < trainingWeekdays.size(); index++) {
            Integer weekday = trainingWeekdays.get(index);

            String fieldPath = "requirements.trainingWeekdays[" + index + "]";

            requireInput(
                    weekday != null
                            && weekday >= 1
                            && weekday <= 7,
                    fieldPath + " 必须为 1～7");

            requireInput(
                    usedWeekdays.add(weekday),
                    "requirements.trainingWeekdays 存在重复星期："
                            + weekday);
        }

        // 8. 明确指定星期时，数量必须与每周训练天数一致。
        if (!trainingWeekdays.isEmpty()) {
            requireInput(
                    trainingWeekdays.size() == requirements.trainingDaysPerWeek().intValue(),
                    "指定的训练星期数量必须等于每周训练天数");
        }

        // 9. 检查需求对象自身的日期关系。
        LocalDate expectedEndsOn;

        try {
            expectedEndsOn = requirements.startsOn()
                    .plusWeeks(requirements.durationWeeks())
                    .minusDays(1);
        } catch (DateTimeException | ArithmeticException exception) {
            throw new IllegalArgumentException(
                    "requirements 的开始日期或持续周数超出有效范围",
                    exception);
        }

        requireInput(
                expectedEndsOn.equals(requirements.endsOn()),
                "requirements.endsOn 与开始日期、持续周数不一致，"
                        + "应为：" + expectedEndsOn);

    }

    /**
     * 检查服务端准备的候选集合，并提取允许使用的动作 ID。
     */
    private Set<Long> collectAllowedExerciseIds(List<WorkoutExerciseCandidate> candidates) {
        requireInput(
                candidates != null && !candidates.isEmpty(),
                "动作候选集合不能为空");

        Set<Long> allowedExerciseIds = new HashSet<>();

        for (int index = 0; index < candidates.size(); index++) {

            WorkoutExerciseCandidate candidate = candidates.get(index);

            String candidatePath = "candidates[" + index + "]";

            requireInput(candidate != null, candidatePath + " 不能为空");
            requireInput(candidate.exerciseId() != null
                    && candidate.exerciseId() > 0, candidatePath + ".exerciseId 必须大于 0");
            requireInput(
                    candidate.name() != null
                            && !candidate.name().isBlank(),
                    candidatePath + ".name 不能为空");

            allowedExerciseIds.add(candidate.exerciseId());

        }
        return allowedExerciseIds;
    }

    /**
     * 模型草稿不符合契约。
     */
    private void requireDraft(
            boolean condiction,
            String message) {

        if (!condiction) {
            throw invalidDraft(message);
        }
    }

    /**
     * 服务端传入的条件不合法。
     */
    private void requireInput(
            boolean condition,
            String message) {

        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }

    private BusinessException invalidDraft(String message) {
        return new BusinessException("AGENT_OUTPUT_INVALID", message, HttpStatus.BAD_GATEWAY);
    }

}
