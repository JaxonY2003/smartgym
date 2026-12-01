package com.jaxon.smart_gym.agent.internal.service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.nutrition.internal.dto.response.MealRecordDraft;
import com.jaxon.smart_gym.nutrition.internal.dto.response.MealPlanDraft;
import com.jaxon.smart_gym.nutrition.internal.service.MealPlanService;
import com.jaxon.smart_gym.nutrition.internal.service.NutritionService;

import tools.jackson.core.JacksonException;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.jaxon.smart_gym.agent.internal.domain.AgentConfirmationStatus;
import com.jaxon.smart_gym.agent.internal.domain.AgentConversationStatus;
import com.jaxon.smart_gym.agent.internal.domain.AgentDraftType;
import com.jaxon.smart_gym.agent.internal.domain.AgentRunStateMachine;
import com.jaxon.smart_gym.agent.internal.domain.AgentRunStatus;
import com.jaxon.smart_gym.agent.internal.domain.AgentStepStatus;
import com.jaxon.smart_gym.agent.internal.dto.ConfirmRunRequest;
import com.jaxon.smart_gym.agent.internal.dto.ConfirmRunResponse;
import com.jaxon.smart_gym.agent.internal.dto.ConfirmRunResponse.CreatedResource;
import com.jaxon.smart_gym.agent.internal.entity.AgentRun;
import com.jaxon.smart_gym.agent.internal.entity.AgentStep;
import com.jaxon.smart_gym.agent.internal.mapper.AgentConfirmationAuditMapper;
import com.jaxon.smart_gym.agent.internal.mapper.AgentConversationMapper;
import com.jaxon.smart_gym.agent.internal.mapper.AgentRunMapper;
import com.jaxon.smart_gym.agent.internal.mapper.AgentStepMapper;
import com.jaxon.smart_gym.agent.internal.model.ExercisePreferenceDraft;
import com.jaxon.smart_gym.agent.internal.model.WorkoutCandidateSelection;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanDraft;
import com.jaxon.smart_gym.agent.internal.model.WorkoutAdjustmentDraft;
import com.jaxon.smart_gym.agent.internal.model.WorkoutAndMealPlanDraft;
import com.jaxon.smart_gym.agent.internal.model.WorkoutMealLink;
import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementResolution;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.profile.internal.service.AvoidedExerciseService;
import com.jaxon.smart_gym.workout.internal.entity.WorkoutPlan;
import com.jaxon.smart_gym.workout.internal.mapper.WorkoutPlanMapper;
import com.jaxon.smart_gym.workout.internal.service.WorkoutService;

import org.springframework.transaction.annotation.Isolation;

import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRevisionDraft;

import lombok.RequiredArgsConstructor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class AgentConfirmationService {

    private final AgentRunMapper runMapper;
    private final AgentConversationMapper conversationMapper;
    private final AgentStepMapper stepMapper;
    private final AgentConfirmationAuditMapper auditMapper;
    private final WorkoutPlanMapper planMapper;
    private final WorkoutService workoutService;
    private final WorkoutPlanDraftValidator draftValidator;
    private final JsonMapper jsonMapper;
    private final Clock clock;
    private final AgentConfirmationIdempotencyService idempotencyService;
    private final WorkoutConfirmationRevalidator confirmationRevalidator;
    private final NutritionService nutritionService;
    private final MealPlanService mealPlanService;
    private final AvoidedExerciseService avoidedExercises;
    private final WorkoutPlanRevisionService workoutRevisions;

    /**
     * 确认决策核心事务。
     *
     * 本阶段：
     * - 实现接受、拒绝、重复决策和过期处理。
     * - 校验保存的草稿与原始需求、候选快照。
     * - 保存正式计划、Run 状态及决策审计。
     *
     * 后续阶段：
     * - 接入 idempotency_record 的请求指纹和响应重放。
     * - 补齐当前档案、器械、目录的复核及并发规则。
     *
     * 在后续阶段完成前，不开放 HTTP 写入口。
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Outcome decide(
            Long userId,
            String runId,
            ConfirmRunRequest request,
            String idempotencyKey,
            String traceId) {

        requireArguments(userId, runId, request, idempotencyKey);

        AgentRun candidate = runMapper.selectById(runId);
        if (candidate == null || !Objects.equals(candidate.getUserId(), userId)) {
            requireOwnerLock(userId);
            throw new BusinessException("RESOURCE_NOT_FOUND", "Agent Run 不存在", HttpStatus.NOT_FOUND);
        }
        // 执行器持有 RUNNING Run 的锁后才写消息。先排除这种状态，避免逆序等待。
        if (AgentRunStatus.RUNNING.name().equals(candidate.getStatus())) {
            requireOwnerLock(userId);
            throw conflict("AGENT_RUN_INVALID_STATE", "当前 Run 不处于待确认状态");
        }
        // 会话先于用户加锁，与消息提交和会话状态更新串行化。
        var conversation = conversationMapper.selectOwnedForUpdate(userId, candidate.getConversationId());
        requireOwnerLock(userId);
        if (conversation == null || AgentConversationStatus.DELETED.name().equals(conversation.getStatus())) {
            throw new BusinessException("RESOURCE_NOT_FOUND", "Agent Run 不存在", HttpStatus.NOT_FOUND);
        }
        if (!AgentConversationStatus.ACTIVE.name().equals(conversation.getStatus())) {
            throw conflict("AGENT_CONVERSATION_ARCHIVED", "请先恢复会话，再处理草稿");
        }

        AgentRun run = runMapper.selectOwnedForUpdate(userId, runId);

        if (run == null) {
            throw new BusinessException(
                    "RESOURCE_NOT_FOUND",
                    "Agent Run 不存在",
                    HttpStatus.NOT_FOUND);
        }

        /*
         * 使用数据库中的规范 Run ID 生成作用域。
         */
        return idempotencyService.executeLocked(
                userId,
                run.getId(),
                request,
                idempotencyKey,
                normalizedRequest -> decideLocked(
                        run,
                        normalizedRequest,
                        idempotencyKey,
                        traceId));
    }

    private void requireOwnerLock(Long userId) {
        if (planMapper.lockOwnerForPlanChange(userId) == null) {
            throw new BusinessException(
                    "AUTH_TOKEN_INVALID",
                    "登录状态无效，请重新登录",
                    HttpStatus.UNAUTHORIZED);
        }
    }

    private Outcome decideLocked(
            AgentRun run,
            ConfirmRunRequest request,
            String idempotencyKey,
            String traceId) {

        Long userId = run.getUserId();
        String runId = run.getId();

        /*
         * 一、检查草稿类型。
         */
        if (!request.draftType().name()
                .equals(run.getDraftType())) {
            throw conflict(
                    "AGENT_DRAFT_TYPE_MISMATCH",
                    "提交的草稿类型与已保存草稿不一致");
        }

        AgentDraftType type = request.draftType();
        String label = switch (type) {
            case WORKOUT_PLAN -> "方案";
            case MEAL_RECORD -> "饮食记录";
            case EXERCISE_PREFERENCE -> "长期避开动作";
            case MEAL_PLAN -> "饮食计划";
            case WORKOUT_AND_MEAL_PLAN -> "训练与饮食计划";
        };
        String auditSuffix = switch (type) {
            case WORKOUT_PLAN -> "WORKOUT_DRAFT";
            default -> type.name() + "_DRAFT";
        };

        boolean accepted = request.accepted();

        /*
         * 二、保留已有的 Run 级重复决定保护。
         *
         * 即使换了幂等键，也不能重复创建计划。
         */
        if (hasState(
                run,
                AgentRunStatus.CONFIRMED,
                AgentConfirmationStatus.CONFIRMED)) {

            if (!accepted) {
                throw decisionConflict();
            }

            // 偏好可由会员删除，已确认 Run 的返回值来自当时的草稿。
            if (type == AgentDraftType.EXERCISE_PREFERENCE) {
                var resource = new CreatedResource(type, readExercisePreference(run).exerciseId());
                return success(label + "已保存", confirmedResponse(runId, List.of(resource)));
            }

            var resources = resourceTypes(type).stream()
                    .map(resourceType -> new CreatedResource(resourceType,
                            findLinkedResourceId(userId, runId, resourceType)))
                    .toList();
            if (resources.stream().anyMatch(resource -> resource.id() == null)) {
                throw invalidStoredState();
            }
            return success(label + "已保存", confirmedResponse(runId, resources));
        }

        if (hasState(
                run,
                AgentRunStatus.REJECTED,
                AgentConfirmationStatus.REJECTED)) {

            if (accepted) {
                throw decisionConflict();
            }

            return success(
                    label + "已拒绝",
                    emptyResponse(
                            runId,
                            AgentRunStatus.REJECTED));
        }

        if (hasState(
                run,
                AgentRunStatus.COMPLETED,
                AgentConfirmationStatus.EXPIRED)) {
            return expired(runId);
        }

        /*
         * 三、只有待确认草稿可以产生新决定。
         */
        if (!hasState(
                run,
                AgentRunStatus.WAITING_CONFIRMATION,
                AgentConfirmationStatus.PENDING)) {
            throw conflict(
                    "AGENT_RUN_INVALID_STATE",
                    "当前 Run 不处于待确认状态");
        }

        if (resourceTypes(type).stream().anyMatch(resourceType -> hasLinkedResource(userId, runId, resourceType))) {
            throw invalidStoredState();
        }

        if (run.getDraftExpiresAt() == null) {
            throw invalidStoredState();
        }

        LocalDateTime decisionTime = nowUTC();

        /*
         * 四、过期仍然正常返回 Outcome。
         *
         * 外层会保存幂等结果，然后一起提交事务。
         */
        if (!run.getDraftExpiresAt().isAfter(decisionTime)) {
            finish(
                    run,
                    AgentRunStatus.COMPLETED,
                    AgentConfirmationStatus.EXPIRED,
                    decisionTime);

            ConfirmRunResponse response = emptyResponse(
                    runId,
                    AgentRunStatus.COMPLETED);

            writeAudit(
                    userId,
                    runId,
                    "SYSTEM",
                    "EXPIRE_" + auditSuffix,
                    request,
                    idempotencyKey,
                    traceId,
                    response);

            return expired(runId);
        }

        /*
         * 五、拒绝路径。
         */
        if (!accepted) {
            finish(
                    run,
                    AgentRunStatus.REJECTED,
                    AgentConfirmationStatus.REJECTED,
                    decisionTime);

            ConfirmRunResponse response = emptyResponse(
                    runId,
                    AgentRunStatus.REJECTED);

            writeAudit(
                    userId,
                    runId,
                    "USER",
                    "REJECT_" + auditSuffix,
                    request,
                    idempotencyKey,
                    traceId,
                    response);

            return success(label + "已拒绝", response);
        }

        /*
         * 六、接受路径。
         */
        var resources = createResources(run, type);

        finish(run, AgentRunStatus.CONFIRMED, AgentConfirmationStatus.CONFIRMED, nowUTC());
        ConfirmRunResponse response = confirmedResponse(runId, resources);
        writeAudit(userId, runId, "USER", "CONFIRM_" + auditSuffix, request, idempotencyKey, traceId, response);
        return success(label + "已保存", response);
    }

    private List<CreatedResource> createResources(AgentRun run, AgentDraftType type) {
        Long userId = run.getUserId();
        String runId = run.getId();

        if (type == AgentDraftType.EXERCISE_PREFERENCE) {
            long exerciseId = readExercisePreference(run).exerciseId();
            avoidedExercises.add(userId, exerciseId);
            return List.of(new CreatedResource(type, exerciseId));
        }

        if (type == AgentDraftType.MEAL_RECORD) {
            var stored = readStoredJson(run.getDraftJson(), SavedMealDraft.class);
            var draft = stored.mealRecord();

            if (draft == null || draft.eatenAt() == null || run.getCreatedAt() == null
                    || draft.eatenAt().toInstant()
                            .isAfter(run.getCreatedAt().toInstant(ZoneOffset.UTC))) {
                throw invalidStoredState();
            }

            return List.of(new CreatedResource(
                    type, nutritionService.createConfirmedAgentMeal(userId, runId, draft)));
        }

        if (type == AgentDraftType.MEAL_PLAN) {
            var stored = readStoredJson(run.getDraftJson(), SavedMealPlanDraft.class);
            return List.of(new CreatedResource(
                    type, mealPlanService.createConfirmedAgentPlan(userId, runId, stored.mealPlan())));
        }

        if (type == AgentDraftType.WORKOUT_AND_MEAL_PLAN) {
            var stored = readStoredJson(run.getDraftJson(), WorkoutAndMealPlanDraft.class);
            var validated = loadAndValidateSavedDraft(run, stored.trainingDraft());
            var meal = stored.mealPlan();

            if (meal == null || meal.date() == null
                    || !WorkoutMealLink.forDate(stored.workoutPlan(), meal.date())
                            .equals(stored.workoutMealLink())) {
                throw invalidStoredState();
            }

            var workout = saveWorkout(run, validated);
            var mealId = mealPlanService.createConfirmedAgentPlan(userId, runId, meal);
            return List.of(workout, new CreatedResource(AgentDraftType.MEAL_PLAN, mealId));
        }

        // 训练调整草稿：先复核来源，再复用训练草稿校验和保存。
        String draftJson = run.getDraftJson();
        JsonNode savedDraft = readStoredJson(draftJson, JsonNode.class);

        if (savedDraft.hasNonNull("revision")) {
            var revisionDraft = readStoredJson(
                    draftJson,
                    WorkoutPlanRevisionDraft.class);

            workoutRevisions.verifySource(userId, revisionDraft);

            var validated = loadAndValidateSavedDraft(
                    run,
                    revisionDraft.asTrainingDraft());

            confirmationRevalidator.revalidate(userId, validated.draft(), validated.requirements());
            var planId = workoutRevisions.saveConfirmedRevision(userId, runId, revisionDraft);
            return List.of(new CreatedResource(AgentDraftType.WORKOUT_PLAN, planId));
        }

        if (savedDraft.hasNonNull("adjustment")) {
            var adjustmentDraft = readStoredJson(draftJson, WorkoutAdjustmentDraft.class);

            WorkoutAdjustmentService.verifySource(
                    workoutService, userId, adjustmentDraft.adjustment());

            var validated = loadAndValidateSavedDraft(run, adjustmentDraft.asTrainingDraft());
            return List.of(saveWorkout(run, validated));
        }

        // 普通训练草稿。
        var draft = readStoredJson(draftJson, WorkoutPlanDraft.class);
        return List.of(saveWorkout(run, loadAndValidateSavedDraft(run, draft)));
    }

    private CreatedResource saveWorkout(AgentRun run, ValidatedWorkoutDraft validated) {
        var draft = validated.draft();
        confirmationRevalidator.revalidate(run.getUserId(), draft, validated.requirements());
        var id = workoutService.createConfirmedAgentPlan(run.getUserId(), run.getId(),
                draft.workoutPlan(), draft.warnings(), draft.assumptions()).id();
        return new CreatedResource(AgentDraftType.WORKOUT_PLAN, id);
    }

    private List<AgentDraftType> resourceTypes(AgentDraftType type) {
        return type == AgentDraftType.WORKOUT_AND_MEAL_PLAN
                ? List.of(AgentDraftType.WORKOUT_PLAN, AgentDraftType.MEAL_PLAN)
                : List.of(type);
    }

    /**
     * 复核已经持久化的草稿及生成条件。
     *
     * 这里使用原始快照；当前条件变化的复核在后续阶段补齐。
     */
    private ValidatedWorkoutDraft loadAndValidateSavedDraft(AgentRun run, WorkoutPlanDraft draft) {

        WorkoutRequirementResolution resolution = readStepOutput(
                run.getId(),
                "RESOLVE_WORKOUT_REQUIREMENTS",
                WorkoutRequirementResolution.class);

        WorkoutCandidateSelection selection = readStepOutput(
                run.getId(),
                "LOAD_WORKOUT_CANDIDATES",
                WorkoutCandidateSelection.class);

        if (!resolution.ready()
                || resolution.requirements() == null
                || selection.status() != WorkoutCandidateSelection.Status.READY) {
            throw invalidStoredState();
        }

        try {
            draftValidator.validate(
                    draft,
                    resolution.requirements(),
                    selection.candidates());
        } catch (BusinessException exception) {
            if ("AGENT_OUTPUT_INVALID".equals(exception.getCode())) {
                // 当前读到的是已保存数据，不能伪装成一次新的模型错误。
                throw invalidStoredState();
            }
            throw exception;
        } catch (IllegalArgumentException exception) {
            throw invalidStoredState();
        }

        return new ValidatedWorkoutDraft(draft, resolution.requirements());

    }

    private <T> T readStepOutput(
            String runId,
            String node,
            Class<T> type) {

        List<AgentStep> steps = stepMapper.selectList(
                new LambdaQueryWrapper<AgentStep>()
                        .eq(AgentStep::getRunId, runId)
                        .eq(AgentStep::getNode, node)
                        .eq(AgentStep::getStatus, AgentStepStatus.SUCCESS.name()));

        // 对本次 Run 的每个生成阶段，要求有且只有一个成功快照。
        if (steps.size() != 1) {
            throw invalidStoredState();
        }

        return readStoredJson(steps.getFirst().getOutputJson(), type);

    }

    private ExercisePreferenceDraft readExercisePreference(AgentRun run) {
        var draft = readStoredJson(run.getDraftJson(), SavedExercisePreferenceDraft.class).exercisePreference();
        if (draft == null) {
            throw invalidStoredState();
        }
        return draft;
    }

    private <T> T readStoredJson(String json, Class<T> type) {
        if (json == null || json.isBlank()) {
            throw invalidStoredState();
        }

        try {
            T value = jsonMapper.readValue(json, type);

            if (value == null) {
                throw invalidStoredState();
            }
            return value;
        } catch (JacksonException | IllegalArgumentException exception) {
            throw invalidStoredState();
        }
    }

    /**
     * 查询时包含逻辑删除的计划。
     *
     * 即使原计划后来被删除，也不能用同一 Run 再建一份。
     */
    private WorkoutPlan findLinkedPlan(
            Long userId,
            String runId) {
        var revision = planMapper.selectRevisionResult(userId, runId);
        if (revision != null) return revision;
        return planMapper.selectOne(
                new LambdaQueryWrapper<WorkoutPlan>()
                        .eq(WorkoutPlan::getUserId, userId)
                        .eq(WorkoutPlan::getConfirmedRunId, runId));
    }

    private boolean hasLinkedResource(Long userId, String runId, AgentDraftType type) {
        return switch (type) {
            case EXERCISE_PREFERENCE -> false; // 偏好是账户级数据，可独立于 Run 添加。
            case WORKOUT_PLAN -> findLinkedPlan(userId, runId) != null;
            case MEAL_PLAN -> mealPlanService.findLinkedPlanId(userId, runId, false) != null;
            default -> findLinkedResourceId(userId, runId, type) != null;
        };
    }

    private Long findLinkedResourceId(Long userId, String runId, AgentDraftType type) {
        if (type == AgentDraftType.MEAL_RECORD) {
            return nutritionService.findConfirmedAgentMealId(userId, runId);
        }
        if (type == AgentDraftType.MEAL_PLAN) {
            return mealPlanService.findLinkedPlanId(userId, runId, true);
        }
        var revision = planMapper.selectRevisionResult(userId, runId);
        if (revision != null) return revision.getId();
        var plan = findLinkedPlan(userId, runId);
        return plan != null && "AGENT".equals(plan.getSource()) ? plan.getId() : null;
    }

    private void finish(
            AgentRun run,
            AgentRunStatus target,
            AgentConfirmationStatus confirmation,
            LocalDateTime completedAt) {

        AgentRunStateMachine.assertTransition(
                AgentRunStatus.WAITING_CONFIRMATION,
                target);

        int affectedRows = runMapper.finishPendingConfirmation(
                run.getUserId(),
                run.getId(),
                run.getDraftType(),
                target.name(),
                confirmation.name(),
                completedAt);

        if (affectedRows != 1) {
            throw conflict(
                    "AGENT_RUN_CONCURRENT_UPDATE",
                    "Agent Run 已发生变化，请重新查询");
        }
    }

    private void writeAudit(
            Long userId,
            String runId,
            String actorType,
            String action,
            ConfirmRunRequest request,
            String idempotencyKey,
            String traceId,
            ConfirmRunResponse response) {

        // LinkedHashMap 允许 comment 为 null。
        Map<String, Object> detail = new LinkedHashMap<>();

        detail.put("accepted", request.accepted());
        detail.put("draftType", request.draftType());
        detail.put("comment", request.comment() == null ? null : request.comment().trim());
        detail.put("idempotencyKey", idempotencyKey);
        detail.put("result", response);

        int affectedRows = auditMapper.insertDecision(
                userId,
                actorType,
                action,
                runId,
                traceId,
                jsonMapper.writeValueAsString(detail));

        if (affectedRows != 1) {
            throw new IllegalStateException("保存确认决策审计失败");
        }
    }

    private void requireArguments(
            Long userId,
            String runId,
            ConfirmRunRequest request,
            String idempotencyKey) {

        if (userId == null || userId < 0) {
            throw new BusinessException(
                    "AUTH_TOKEN_INVALID",
                    "登录状态无效，请重新登录",
                    HttpStatus.UNAUTHORIZED);
        }

        if (runId == null || runId.isBlank() || runId.length() > 64) {
            throw new IllegalArgumentException("runId 不合法");
        }

        Objects.requireNonNull(request, "request 不能为空");
        Objects.requireNonNull(request.accepted(), "accepted 不能为空");
        Objects.requireNonNull(request.draftType(), "draftType 不能为空");

        if (idempotencyKey == null
                || idempotencyKey.isBlank()
                || idempotencyKey.length() > 128) {
            throw new IllegalArgumentException(
                    "Idempotency-Key 不合法");
        }

        if (request.comment() != null
                && request.comment().length() > 1000) {
            throw new IllegalArgumentException("comment 过长");
        }
    }

    private boolean hasState(
            AgentRun run,
            AgentRunStatus status,
            AgentConfirmationStatus confirmation) {
        return status.name().equals(run.getStatus())
                && confirmation.name().equals(run.getConfirmationStatus());
    }

    private LocalDateTime nowUTC() {
        return LocalDateTime.ofInstant(
                clock.instant(),
                ZoneOffset.UTC)
                .truncatedTo(ChronoUnit.MILLIS);
    }

    private ConfirmRunResponse confirmedResponse(String runId, List<CreatedResource> resources) {
        return new ConfirmRunResponse(runId, AgentRunStatus.CONFIRMED, resources);
    }

    private ConfirmRunResponse emptyResponse(
            String runId,
            AgentRunStatus status) {
        return new ConfirmRunResponse(
                runId,
                status,
                List.of());
    }

    private Outcome success(
            String message,
            ConfirmRunResponse response) {

        return new Outcome(
                HttpStatus.OK,
                "OK",
                message,
                response);
    }

    private Outcome expired(String runId) {

        return new Outcome(
                HttpStatus.CONFLICT,
                "AGENT_DRAFT_EXPIRED",
                "草稿已过期，请重新生成",
                emptyResponse(runId, AgentRunStatus.COMPLETED));
    }

    private BusinessException decisionConflict() {
        return conflict(
                "AGENT_CONFIRMATION_CONFLICT",
                "这份草稿已有最终决定，不能改为相反决定");
    }

    private BusinessException conflict(
            String code,
            String message) {
        return new BusinessException(code, message, HttpStatus.CONFLICT);
    }

    private BusinessException invalidStoredState() {
        return new BusinessException(
                "AGENT_DRAFT_INVALID",
                "已保存的草稿或关联状态不完整，暂时无法确认",
                HttpStatus.INTERNAL_SERVER_ERROR);
    }

    /**
     * 需要提交状态后再返回的业务结果。
     *
     * 例如：
     * EXPIRED 必须落库，但 HTTP 仍然返回 409。
     */
    public record Outcome(
            HttpStatus httpStatus,
            String code,
            String message,
            ConfirmRunResponse data) {
    }

    private record SavedExercisePreferenceDraft(ExercisePreferenceDraft exercisePreference) {
    }

    private record SavedMealDraft(MealRecordDraft mealRecord) {
    }

    private record SavedMealPlanDraft(MealPlanDraft mealPlan) {
    }

    private record ValidatedWorkoutDraft(
            WorkoutPlanDraft draft,
            WorkoutPlanRequirements requirements) {
    }
}