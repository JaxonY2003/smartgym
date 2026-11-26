package com.jaxon.smart_gym.agent.internal.service;

import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;
import com.jaxon.smart_gym.agent.internal.domain.AgentMessageRole;
import com.jaxon.smart_gym.agent.internal.gateway.AgentModelGateway;
import com.jaxon.smart_gym.agent.internal.model.AgentChatMessage;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements.EquipmentScope;
import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementExtraction;
import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementPatch;
import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementPatch.Field;
import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementPatch.EquipmentPreference;
import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementResolution;
import com.jaxon.smart_gym.agent.internal.model.WorkoutTaskState;
import com.jaxon.smart_gym.agent.internal.prompt.WorkoutRequirementPromptBuilder;
import com.jaxon.smart_gym.common.exception.BusinessException;

@Service
public class WorkoutPlanRequirementsResolver {

    private static final Set<String> GOALS = Set.of(
            "MUSCLE_GAIN",
            "FAT_LOSS",
            "BODY_SHAPING",
            "MAINTENANCE");

    private static final int DEFAULT_DURATION_WEEKS = 4;

    // 本版产品限制，后续可以移入配置。
    private static final int MAX_DURATION_WEEKS = 52;
    private static final int MAX_SESSION_MINUTES = 1440;

    private static final Pattern RELATIVE_WEEKDAY = Pattern.compile("(本周|下周)([一二三四五六日天])");

    private final WorkoutRequirementPromptBuilder promptBuilder;
    private final AgentModelGateway modelGateway;

    public WorkoutPlanRequirementsResolver(
            WorkoutRequirementPromptBuilder promptBuilder,
            AgentModelGateway modelGateway) {

        this.promptBuilder = promptBuilder;
        this.modelGateway = modelGateway;
    }

    public WorkoutRequirementResolution resolve(
            String userMessage,
            List<AgentChatMessage> history,
            HealthCoachContext context) {

        if (userMessage == null || userMessage.isBlank()) {
            throw new IllegalArgumentException("userMessage 不能为空");
        }

        requireContext(context);

        var prompt = promptBuilder.build(
                userMessage,
                history,
                context);

        // 已有网关负责模型异常及 JSON 转换异常。
        // 这里不将异常吞掉并转换成“缺少参数”。
        WorkoutRequirementExtraction extraction = modelGateway.generateStructured(
                prompt,
                WorkoutRequirementExtraction.class);

        validateExtraction(extraction);

        // 简短回答只在上一轮为器械单项追问时确定性承接。
        // 仍然保留其他字段及其歧义，不用它吞掉模型输出错误或补造训练参数。
        var equipmentReply = WorkoutEquipmentClarification.resolveReply(userMessage, history);
        if (equipmentReply.isPresent()) {
            WorkoutRequirementPatch current = extraction.current();
            current = new WorkoutRequirementPatch(
                    current.goal(), current.durationWeeks(), current.trainingDaysPerWeek(),
                    current.maxSessionMinutes(), current.startsOnText(), current.trainingWeekdays(),
                    equipmentReply.get(),
                    current.unresolvedFields().stream()
                            .filter(field -> field != Field.EQUIPMENT_SCOPE).toList());
            extraction = new WorkoutRequirementExtraction(current, extraction.history());
        }

        return merge(extraction, context);
    }

    /**
     * 包内可见，方便同 package 下的单元测试直接测试合并规则。
     */
    WorkoutRequirementResolution merge(
            WorkoutRequirementExtraction extraction,
            HealthCoachContext context) {

        requireContext(context);
        validateExtraction(extraction);

        WorkoutRequirementPatch current = extraction.current();
        WorkoutRequirementPatch history = extraction.history();

        var issues = new LinkedHashMap<Field, String>();
        var assumptions = new ArrayList<String>();

        Pick<String> goal = pick(
                Field.GOAL,
                current.goal(),
                history.goal(),
                profileGoal(context),
                null,
                extraction);

        Pick<Integer> weeks = pick(
                Field.DURATION_WEEKS,
                current.durationWeeks(),
                history.durationWeeks(),
                null,
                DEFAULT_DURATION_WEEKS,
                extraction);

        Pick<Integer> days = pick(
                Field.TRAINING_DAYS_PER_WEEK,
                current.trainingDaysPerWeek(),
                history.trainingDaysPerWeek(),
                context.weeklyTrainingDays(),
                null,
                extraction);

        Pick<Integer> minutes = pick(
                Field.MAX_SESSION_MINUTES,
                current.maxSessionMinutes(),
                history.maxSessionMinutes(),
                context.maxSessionMinutes(),
                null,
                extraction);

        Pick<List<Integer>> weekdays = pick(
                Field.TRAINING_WEEKDAYS,
                current.trainingWeekdays(),
                history.trainingWeekdays(),
                null,
                List.of(),
                extraction);

        Pick<String> startText = pick(
                Field.STARTS_ON,
                current.startsOnText(),
                history.startsOnText(),
                null,
                context.targetDate().toString(),
                extraction);

        EquipmentPreference profileEquipmentPreference = null;

        if (context.equipmentConfigured()) {
            if (context.availableEquipment() == null) {
                throw new IllegalArgumentException(
                        "已配置器械时，availableEquipment 不能为 null");
            }

            profileEquipmentPreference = context.availableEquipment().isEmpty()
                    ? EquipmentPreference.BODYWEIGHT_ONLY
                    : EquipmentPreference.PROFILE;
        }

        Pick<EquipmentPreference> equipmentPreference = pick(
                Field.EQUIPMENT_SCOPE,
                current.equipmentPreference(),
                history.equipmentPreference(),
                profileEquipmentPreference,
                null,
                extraction);

        /*
         * 用户本轮只指定“周一、三、五”时，
         * 从这三个星期推导本次每周训练三天。
         *
         * 不让档案中的五天覆盖用户指定的三个星期。
         *
         * 用户明确说了“三四天”时，days 的来源为 CURRENT，
         * 值为 null；此时也不会通过推导消除歧义。
         */
        if (weekdays.value() != null && !weekdays.value().isEmpty()) {
            boolean currentWeekdaysOverrideOlderCount = weekdays.source() == Source.CURRENT
                    && days.source() != Source.CURRENT;

            boolean historyWeekdaysOverrideProfileCount = weekdays.source() == Source.HISTORY
                    && (days.source() == Source.PROFILE
                            || days.source() == Source.NONE);

            if (currentWeekdaysOverrideOlderCount
                    || historyWeekdaysOverrideProfileCount) {

                days = new Pick<>(
                        weekdays.value().size(),
                        weekdays.source());
            }
        }

        if (goal.value() == null || !GOALS.contains(goal.value())) {
            issues.put(
                    Field.GOAL,
                    "请明确主要目标：增肌、减脂、塑形或维持状态。");
        }

        if (!inRange(weeks.value(), 1, MAX_DURATION_WEEKS)) {
            issues.put(
                    Field.DURATION_WEEKS,
                    "请明确计划周期，本版支持 1～"
                            + MAX_DURATION_WEEKS + " 周。");
        }

        if (!inRange(days.value(), 1, 7)) {
            issues.put(
                    Field.TRAINING_DAYS_PER_WEEK,
                    "请明确每周训练几天，需要为 1～7 天。");
        }

        if (!inRange(minutes.value(), 1, MAX_SESSION_MINUTES)) {
            issues.put(
                    Field.MAX_SESSION_MINUTES,
                    "请明确每次训练的时长上限，单位为分钟。");
        }

        if (weekdays.value() == null) {
            issues.put(
                    Field.TRAINING_WEEKDAYS,
                    "请明确训练星期，也可以说明由我安排具体星期。");
        } else if (!weekdays.value().isEmpty()
                && days.value() != null
                && weekdays.value().size() != days.value()) {

            issues.put(
                    Field.TRAINING_WEEKDAYS,
                    "每周训练天数与指定星期数量不一致，请明确具体星期，"
                            + "或说明由我重新安排。");
        }

        EquipmentScope equipmentScope = null;

        if (equipmentPreference.value() == null) {
            issues.put(
                    Field.EQUIPMENT_SCOPE,
                    context.equipmentConfigured()
                            ? WorkoutEquipmentClarification.RANGE_QUESTION
                            : WorkoutEquipmentClarification.MISSING_CONFIGURATION_QUESTION);
        } else if (equipmentPreference.value() == EquipmentPreference.BODYWEIGHT_ONLY) {
            equipmentScope = EquipmentScope.BODYWEIGHT_ONLY;
        } else if (equipmentPreference.value() == EquipmentPreference.ANY_AVAILABLE) {
            // 用户允许徒手，不代表实际拥有器械。只使用真实配置；无配置时选择已获允许的徒手范围。
            boolean hasConfiguredEquipment = context.equipmentConfigured()
                    && !context.availableEquipment().isEmpty();
            equipmentScope = hasConfiguredEquipment
                    ? EquipmentScope.PROFILE
                    : EquipmentScope.BODYWEIGHT_ONLY;
            assumptions.add(hasConfiguredEquipment
                    ? "你接受徒手或器械训练，将从徒手动作和已保存器械可完成的动作中选择。"
                    : context.equipmentConfigured()
                            ? "你接受徒手或器械训练，当前保存的是徒手配置，本次按徒手安排。"
                            : "你接受徒手或器械训练，当前尚未保存器械配置，本次先按徒手安排。");
        } else if (!context.equipmentConfigured()) {
            issues.put(Field.EQUIPMENT_SCOPE, WorkoutEquipmentClarification.PROFILE_REQUIRED_QUESTION);
        } else {
            equipmentScope = EquipmentScope.PROFILE;
        }

        LocalDate startsOn = resolveStartDate(
                startText,
                context.targetDate(),
                issues);

        LocalDate endsOn = null;

        if (startsOn != null
                && inRange(weeks.value(), 1, MAX_DURATION_WEEKS)) {
            try {
                endsOn = startsOn
                        .plusWeeks(weeks.value())
                        .minusDays(1);
            } catch (DateTimeException | ArithmeticException error) {
                issues.put(
                        Field.STARTS_ON,
                        "开始日期和计划周期超出支持范围，请重新指定。");
            }
        }

        if (weeks.source() == Source.DEFAULT) {
            assumptions.add(
                    "未指定计划周期，暂按 "
                            + DEFAULT_DURATION_WEEKS + " 周安排。");
        }

        if (startText.source() == Source.DEFAULT) {
            assumptions.add(
                    "未指定开始日期，按本次日期 "
                            + context.targetDate() + " 开始。");
        }

        if (!issues.isEmpty()) {
            String question = issues.values().stream()
                    .collect(Collectors.joining(
                            "\n",
                            WorkoutEquipmentClarification.PREFIX,
                            ""));

            return WorkoutRequirementResolution.clarify(
                    issues.keySet().stream()
                            .map(Field::key)
                            .toList(),
                    question,
                    assumptions);
        }

        WorkoutPlanRequirements requirements = new WorkoutPlanRequirements(
                goal.value(),
                startsOn,
                endsOn,
                weeks.value(),
                days.value(),
                minutes.value(),
                weekdays.value().stream().sorted().toList(),
                equipmentScope);

        return WorkoutRequirementResolution.ready(
                requirements,
                assumptions);

    }

    public WorkoutTaskState.Turn resolveTask(
            String userMessage,
            List<AgentChatMessage> history,
            HealthCoachContext healthContext,
            WorkoutTaskState.Context taskContext) {

        if (userMessage == null || userMessage.isBlank()) {
            throw new IllegalArgumentException(
                    "userMessage 不能为空");
        }

        requireContext(healthContext);
        Objects.requireNonNull(taskContext, "taskContext");

        if (!Objects.equals(
                healthContext.userId(),
                taskContext.userId())) {
            throw new IllegalArgumentException(
                    "健康上下文与任务用户不一致");
        }

        var prompt = promptBuilder.buildForTask(
                userMessage,
                history,
                healthContext,
                taskContext.previous());

        WorkoutTaskState.Extraction extraction = modelGateway.generateStructured(
                prompt,
                WorkoutTaskState.Extraction.class);

        validateTaskExtraction(extraction, userMessage);

        WorkoutRequirementPatch current = extraction.current();

        /*
         * 复用现有器械短答规则。
         *
         * 有任务状态时，只使用该任务保存的服务端追问。
         * READY 状态没有需求追问，不复活旧追问。
         * RESTART 不承接旧任务的追问。
         */
        List<AgentChatMessage> clarificationHistory = List.of();

        if (extraction.action() == WorkoutTaskState.Action.CONTINUE) {
            WorkoutTaskState previous = taskContext.previous();

            if (previous == null) {
                clarificationHistory = history;
            } else if (previous.phase() == WorkoutTaskState.Phase.COLLECTING) {
                clarificationHistory = List.of(
                        new AgentChatMessage(
                                AgentMessageRole.ASSISTANT,
                                previous.lastQuestion()));
            }
        }

        var equipmentReply = WorkoutEquipmentClarification.resolveReply(
                userMessage,
                clarificationHistory);

        if (equipmentReply.isPresent()) {
            current = new WorkoutRequirementPatch(
                    current.goal(),
                    current.durationWeeks(),
                    current.trainingDaysPerWeek(),
                    current.maxSessionMinutes(),
                    current.startsOnText(),
                    current.trainingWeekdays(),
                    equipmentReply.get(),
                    current.unresolvedFields().stream()
                            .filter(field -> field != Field.EQUIPMENT_SCOPE)
                            .toList());
        }

        current = normalizeTaskDate(
                current,
                healthContext.targetDate());

        WorkoutTaskStatePolicy.Accumulated accumulated = WorkoutTaskStatePolicy.accumulate(
                taskContext,
                extraction.action(),
                current,
                healthContext.targetDate());

        /*
         * 所有用户明确条件已经由 Java 合成。
         *
         * 将它们作为“历史明确条件”交给既有 merge：
         * 明确条件 -> 档案 -> 默认值。
         *
         * merge 中的歧义阻断、星期推导、器械规则继续生效。
         */
        WorkoutRequirementResolution resolution = merge(
                new WorkoutRequirementExtraction(
                        WorkoutTaskState.emptyPatch(),
                        accumulated.explicit()),
                healthContext);

        WorkoutTaskState next = new WorkoutTaskState(
                WorkoutTaskState.CURRENT_SCHEMA_VERSION,
                accumulated.taskId(),
                resolution.ready()
                        ? WorkoutTaskState.Phase.READY
                        : WorkoutTaskState.Phase.COLLECTING,
                accumulated.explicit(),
                accumulated.sources(),
                resolution.missingFields(),
                resolution.clarificationQuestion());

        return new WorkoutTaskState.Turn(
                resolution,
                new WorkoutTaskState.Update(taskContext, next));
    }

    private void validateTaskExtraction(
            WorkoutTaskState.Extraction extraction,
            String userMessage) {

        if (extraction == null
                || extraction.action() == null
                || extraction.current() == null) {
            throw invalidOutput(
                    "缺少 action 或 current");
        }

        validatePatch(extraction.current());

        if (extraction.action() == WorkoutTaskState.Action.RESTART) {
            String evidence = extraction.restartEvidence();

            if (evidence == null
                    || evidence.isBlank()
                    || !userMessage.contains(evidence)) {
                throw invalidOutput(
                        "重新开始任务缺少当前消息中的原文依据");
            }
        } else if (extraction.restartEvidence() != null) {
            throw invalidOutput(
                    "CONTINUE 不应包含 restartEvidence");
        }
    }

    private WorkoutRequirementPatch normalizeTaskDate(
            WorkoutRequirementPatch current,
            LocalDate referenceDate) {

        if (current.startsOnText() == null) {
            return current;
        }

        String absoluteDate;

        try {
            absoluteDate = parseDate(
                    current.startsOnText().strip(),
                    referenceDate).toString();
        } catch (DateTimeException | ArithmeticException error) {
            List<Field> unresolved = new ArrayList<>(
                    current.unresolvedFields());

            if (!unresolved.contains(Field.STARTS_ON)) {
                unresolved.add(Field.STARTS_ON);
            }

            return new WorkoutRequirementPatch(
                    current.goal(),
                    current.durationWeeks(),
                    current.trainingDaysPerWeek(),
                    current.maxSessionMinutes(),
                    null,
                    current.trainingWeekdays(),
                    current.equipmentPreference(),
                    List.copyOf(unresolved));
        }

        return new WorkoutRequirementPatch(
                current.goal(),
                current.durationWeeks(),
                current.trainingDaysPerWeek(),
                current.maxSessionMinutes(),
                absoluteDate,
                current.trainingWeekdays(),
                current.equipmentPreference(),
                current.unresolvedFields());
    }

    private <T> Pick<T> pick(
            Field field,
            T currentValue,
            T historyValue,
            T profileValue,
            T defaultValue,
            WorkoutRequirementExtraction extraction) {

        if (extraction.current().unresolvedFields().contains(field)) {
            return new Pick<>(null, Source.CURRENT);
        }
        if (currentValue != null) {
            return new Pick<>(currentValue, Source.CURRENT);
        }
        if (extraction.history().unresolvedFields().contains(field)) {
            return new Pick<>(null, Source.HISTORY);
        }

        if (historyValue != null) {
            return new Pick<>(historyValue, Source.HISTORY);
        }

        if (profileValue != null) {
            return new Pick<>(profileValue, Source.PROFILE);
        }
        if (defaultValue != null) {
            return new Pick<>(defaultValue, Source.DEFAULT);
        }

        return new Pick<>(null, Source.NONE);

    }

    private String profileGoal(HealthCoachContext context) {
        List<String> goals = context.goals() == null
                ? List.of()
                : context.goals().stream()
                        .filter(Objects::nonNull)
                        .distinct()
                        .toList();

        // 多个目标时，不能擅自选择第一个作为主要目标
        if (goals.size() != 1 || !GOALS.contains(goals.getFirst())) {
            return null;
        }

        return goals.getFirst();
    }

    private LocalDate resolveStartDate(
            Pick<String> choice,
            LocalDate baseDate,
            Map<Field, String> issues) {

        if (choice.value() == null) {
            issues.put(
                    Field.STARTS_ON,
                    "请明确开始日期，例如 yyyy-MM-dd 或下周一。");
            return null;
        }

        String text = choice.value().trim();

        // 历史消息没有时间戳，不能把旧的“明天”重新按今天计算。
        if (choice.source() == Source.HISTORY
                && !text.matches("\\d{4}-\\d{2}-\\d{2}")) {
            issues.put(
                    Field.STARTS_ON,
                    "历史中的相对日期无法可靠确定，请重新明确开始日期。");
            return null;
        }

        try {
            LocalDate date = parseDate(text, baseDate);

            // 本版按从本次日期起的未来训练计划处理。
            if (date.isBefore(baseDate)) {
                issues.put(
                        Field.STARTS_ON,
                        "请指定 " + baseDate + " 或之后的开始日期。");
                return null;
            }

            return date;

        } catch (DateTimeException error) {
            issues.put(
                    Field.STARTS_ON,
                    "暂时无法确定开始日期，请使用 yyyy-MM-dd，"
                            + "或今天、明天、后天、本周几、下周几。");
            return null;
        }
    }

    private LocalDate parseDate(String text, LocalDate baseDate) {
        return switch (text) {
            case "今天" -> baseDate;
            case "明天" -> baseDate.plusDays(1);
            case "后天" -> baseDate.plusDays(2);
            default -> {
                Matcher matcher = RELATIVE_WEEKDAY.matcher(text);

                if (matcher.matches()) {
                    String token = matcher.group(2)
                            .replace('天', '日');

                    int weekday = "一二三四五六日".indexOf(token) + 1;

                    LocalDate monday = baseDate.with(
                            TemporalAdjusters.previousOrSame(
                                    DayOfWeek.MONDAY));

                    if ("下周".equals(matcher.group(1))) {
                        monday = monday.plusWeeks(1);
                    }

                    yield monday.plusDays(weekday - 1);
                }

                yield LocalDate.parse(text);
            }
        };
    }

    private void validateExtraction(WorkoutRequirementExtraction extraction) {
        if (extraction == null
                || extraction.current() == null
                || extraction.history() == null) {
            throw invalidOutput("缺少 current 或 history");
        }

        validatePatch(extraction.current());
        validatePatch(extraction.history());
    }

    private void validatePatch(WorkoutRequirementPatch patch) {
        if (patch.unresolvedFields() == null
                || patch.unresolvedFields().stream()
                        .anyMatch(Objects::isNull)) {
            throw invalidOutput("unresolvedFields 不合法");
        }

        if (patch.goal() != null && !GOALS.contains(patch.goal())) {
            throw invalidOutput("goal 不属于允许值");
        }

        if (patch.startsOnText() != null
                && patch.startsOnText().isBlank()) {
            throw invalidOutput("startsOnText 不能为空白");
        }

        if (patch.trainingWeekdays() != null) {
            List<Integer> weekdays = patch.trainingWeekdays();

            if (weekdays.stream().anyMatch(
                    day -> day == null || day < 1 || day > 7)
                    || new HashSet<>(weekdays).size() != weekdays.size()) {
                throw invalidOutput("trainingWeekdays 不合法");
            }
        }

        for (Field field : patch.unresolvedFields()) {
            Object value = switch (field) {
                case GOAL -> patch.goal();
                case DURATION_WEEKS -> patch.durationWeeks();
                case TRAINING_DAYS_PER_WEEK ->
                    patch.trainingDaysPerWeek();
                case MAX_SESSION_MINUTES ->
                    patch.maxSessionMinutes();
                case STARTS_ON -> patch.startsOnText();
                case TRAINING_WEEKDAYS -> patch.trainingWeekdays();
                case EQUIPMENT_SCOPE -> patch.equipmentPreference();
            };

            if (value != null) {
                throw invalidOutput(
                        field.key() + " 同时存在明确值和歧义标记");
            }
        }
    }

    private void requireContext(HealthCoachContext context) {
        if (context == null
                || context.targetDate() == null
                || context.timezone() == null
                || context.timezone().isBlank()) {
            throw new IllegalArgumentException("需要已加载日期和时区的 HealthCoachContext");
        }
    }

    private boolean inRange(Integer value, int min, int max) {
        return value != null && value >= min && value <= max;
    }

    private BusinessException invalidOutput(String reason) {
        return new BusinessException(
                "AGENT_OUTPUT_INVALID",
                "模型返回的训练条件提取结果不合法：" + reason,
                HttpStatus.BAD_GATEWAY);
    }

    private enum Source {
        CURRENT,
        HISTORY,
        PROFILE,
        DEFAULT,
        NONE
    }

    private record Pick<T>(T value, Source source) {
    }

}
