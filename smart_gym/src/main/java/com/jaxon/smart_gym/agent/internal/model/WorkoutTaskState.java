package com.jaxon.smart_gym.agent.internal.model;

import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementPatch.Field;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 一个训练任务在某次成功回复之后的结构化状态。
 *
 * explicit 只保存用户明确提出或明确确认的条件。
 * 不保存从健康档案、默认值中补出的条件。
 */
public record WorkoutTaskState(
        int schemaVersion,
        String taskId,
        Phase phase,
        WorkoutRequirementPatch explicit,
        Map<Field, FieldSource> sources,
        List<String> missingFields,
        String lastQuestion,
        JointMealRequest jointMealRequest,
        WorkoutRevisionTask revisionTask) {

    public WorkoutTaskState(int schemaVersion, String taskId, Phase phase, WorkoutRequirementPatch explicit,
            Map<Field, FieldSource> sources, List<String> missingFields, String lastQuestion) {
        this(schemaVersion, taskId, phase, explicit, sources, missingFields, lastQuestion, null, null);
    }

    public WorkoutTaskState(
            int schemaVersion,
            String taskId,
            Phase phase,
            WorkoutRequirementPatch explicit,
            Map<Field, FieldSource> sources,
            List<String> missingFields,
            String lastQuestion,
            JointMealRequest jointMealRequest) {

        this(
                schemaVersion,
                taskId,
                phase,
                explicit,
                sources,
                missingFields,
                lastQuestion,
                jointMealRequest,
                null);
    }

    public WorkoutTaskState withJointMealRequest(JointMealRequest request) {
        return new WorkoutTaskState(schemaVersion, taskId, phase, explicit, sources, missingFields, lastQuestion,
                request, revisionTask);
    }

    /**
     * Original joint request and resolved meal date, retained during workout
     * clarification.
     */
    public record JointMealRequest(String originalContent, LocalDate date, boolean needsDate) {
        public JointMealRequest {
            if (originalContent == null || originalContent.isBlank() || originalContent.length() > 10000
                    || (date != null && needsDate)) {
                throw new IllegalArgumentException("联合计划的饮食需求无效");
            }
        }
    }

    public static final int CURRENT_SCHEMA_VERSION = 1;

    public WorkoutTaskState {
        if (schemaVersion != CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException(
                    "不支持的训练任务状态版本");
        }

        if (jointMealRequest != null && revisionTask != null) {
            throw new IllegalArgumentException(
                    "联合计划任务和计划修订任务不能同时存在");
        }

        requireId(taskId, "taskId");
        Objects.requireNonNull(phase, "phase");

        explicit = copyPatch(explicit);
        sources = Map.copyOf(
                Objects.requireNonNull(sources, "sources"));
        missingFields = List.copyOf(
                Objects.requireNonNull(missingFields, "missingFields"));

        if (lastQuestion != null && lastQuestion.length() > 2000) {
            throw new IllegalArgumentException(
                    "训练任务追问过长");
        }

        if (phase == Phase.COLLECTING) {
            if (missingFields.isEmpty()
                    || lastQuestion == null
                    || lastQuestion.isBlank()) {
                throw new IllegalArgumentException(
                        "COLLECTING 必须包含缺失字段和追问");
            }
        } else {
            if (!missingFields.isEmpty() || lastQuestion != null) {
                throw new IllegalArgumentException(
                        "READY 不应包含未完成的需求追问");
            }
        }

        // 保存后的日期必须是绝对日期，不能把“明天”留到下一轮重算。
        if (explicit.startsOnText() != null) {
            LocalDate.parse(explicit.startsOnText());
        }

        Set<Field> suppliedFields = EnumSet.noneOf(Field.class);

        for (Field field : Field.values()) {
            if (value(explicit, field) != null
                    || explicit.unresolvedFields().contains(field)) {
                suppliedFields.add(field);
            }
        }

        if (!sources.keySet().equals(suppliedFields)) {
            throw new IllegalArgumentException(
                    "明确条件及歧义必须有对应来源");
        }
    }

    /**
     * READY 只表示训练条件已解析完整。
     *
     * 草稿是否待确认、是否已保存正式计划，
     * 仍由现有 AgentRun 和确认状态管理。
     */
    public enum Phase {
        COLLECTING,
        READY
    }

    /**
     * 本轮是延续原任务，还是明确重新开始。
     */
    public enum Action {
        CONTINUE,
        RESTART
    }

    /**
     * 某个字段最后一次由哪个用户请求改变。
     *
     * unresolved 也是一次有效改变，因此同样保存来源。
     */
    public record FieldSource(
            String runId,
            int requestSequenceNo,
            LocalDate referenceDate) {

        public FieldSource {
            requireId(runId, "runId");

            if (requestSequenceNo <= 0) {
                throw new IllegalArgumentException(
                        "requestSequenceNo 必须为正数");
            }

            Objects.requireNonNull(referenceDate, "referenceDate");
        }
    }

    /**
     * 服务端加载的本轮上下文。
     *
     * 用户、会话、Run、请求消息、版本均不能由模型指定。
     */
    public record Context(
            Long userId,
            String conversationId,
            String runId,
            String requestMessageId,
            int requestSequenceNo,
            long expectedVersion,
            WorkoutTaskState previous) {

        public Context {
            if (userId == null || userId <= 0) {
                throw new IllegalArgumentException("userId 不合法");
            }

            requireId(conversationId, "conversationId");
            requireId(runId, "runId");
            requireId(requestMessageId, "requestMessageId");

            if (requestSequenceNo <= 0 || expectedVersion < 0) {
                throw new IllegalArgumentException(
                        "任务状态序号或版本不合法");
            }

            if ((previous == null) != (expectedVersion == 0)) {
                throw new IllegalArgumentException(
                        "previous 与 expectedVersion 不一致");
            }
        }
    }

    /**
     * 尚未提交的状态更新。
     *
     * Resolver 只能产生这个对象，不能直接写数据库。
     */
    public record Update(
            Context context,
            WorkoutTaskState next) {

        public Update {
            Objects.requireNonNull(context, "context");
            Objects.requireNonNull(next, "next");
        }
    }

    /**
     * 本轮需求解析结果。
     */
    public record Turn(
            WorkoutRequirementResolution resolution,
            Update update) {

        public Turn {
            Objects.requireNonNull(resolution, "resolution");
            Objects.requireNonNull(update, "update");
        }
    }

    /**
     * 新版模型输出。
     *
     * 模型只提取本轮补丁，不负责重建旧状态。
     */
    public record Extraction(
            Action action,

            @Schema(nullable = true) String restartEvidence,

            WorkoutRequirementPatch current) {
    }

    /**
     * 给模型的轻量提示。
     *
     * 不包含 userId、Run ID、字段来源或完整健康档案。
     */
    public Map<String, Object> promptHint() {

        if (revisionTask != null) {
            return Map.of(
                    "taskType", "WORKOUT_PLAN_REVISION",
                    "phase", phase.name(),
                    "revisionTask", revisionTask,
                    "missingFields", missingFields,
                    "lastQuestion", lastQuestion == null ? "" : lastQuestion);
        }

        var hint = new java.util.LinkedHashMap<String, Object>();
        hint.putAll(Map.of(
                "taskType", jointMealRequest == null ? "WORKOUT_PLAN" : "WORKOUT_AND_MEAL_PLAN",
                "phase", phase.name(),
                "explicit", explicit,
                "missingFields", missingFields,
                "lastQuestion", lastQuestion == null ? "" : lastQuestion));
        if (jointMealRequest != null && jointMealRequest.needsDate() && phase == Phase.READY) {
            hint.put("awaitingMealDate", true);
        }
        return Map.copyOf(hint);
    }

    public static WorkoutRequirementPatch emptyPatch() {
        return new WorkoutRequirementPatch(
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                List.of());
    }

    public static Object value(
            WorkoutRequirementPatch patch,
            Field field) {

        return switch (field) {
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
    }

    public static WorkoutRequirementPatch copyPatch(
            WorkoutRequirementPatch patch) {

        Objects.requireNonNull(patch, "patch");

        return new WorkoutRequirementPatch(
                patch.goal(),
                patch.durationWeeks(),
                patch.trainingDaysPerWeek(),
                patch.maxSessionMinutes(),
                patch.startsOnText(),
                patch.trainingWeekdays() == null
                        ? null
                        : List.copyOf(patch.trainingWeekdays()),
                patch.equipmentPreference(),
                List.copyOf(
                        Objects.requireNonNull(
                                patch.unresolvedFields(),
                                "unresolvedFields")));
    }

    private static void requireId(String value, String field) {
        if (value == null || value.isBlank() || value.length() > 64) {
            throw new IllegalArgumentException(field + " 不合法");
        }
    }
}