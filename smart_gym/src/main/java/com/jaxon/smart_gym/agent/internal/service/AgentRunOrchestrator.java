package com.jaxon.smart_gym.agent.internal.service;

import com.jaxon.smart_gym.identity.internal.service.RefreshTokenService;

import lombok.RequiredArgsConstructor;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;
import com.jaxon.smart_gym.agent.internal.context.HealthCoachContextLoader;
import com.jaxon.smart_gym.agent.internal.domain.AgentIntent;
import com.jaxon.smart_gym.agent.internal.domain.QaContextRequirement;
import com.jaxon.smart_gym.agent.internal.dto.AgentRunExecutionResponse;
import com.jaxon.smart_gym.agent.internal.dto.KnowledgeSourceRef;
import com.jaxon.smart_gym.agent.internal.dto.SendMessageRequest;
import com.jaxon.smart_gym.agent.internal.entity.AgentRun;
import com.jaxon.smart_gym.agent.internal.gateway.AgentModelErrors;
import com.jaxon.smart_gym.agent.internal.model.AgentChatMessage;
import com.jaxon.smart_gym.agent.internal.model.AgentHistoryWindow;
import com.jaxon.smart_gym.agent.internal.model.AgentIntentDecision;
import com.jaxon.smart_gym.agent.internal.model.AgentPrompt;
import com.jaxon.smart_gym.agent.internal.model.AgentTaskExecution;
import com.jaxon.smart_gym.agent.internal.model.WorkoutCandidateSelection;
import com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseRecheckResult;
import com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseCandidate;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanDraft;
import com.jaxon.smart_gym.agent.internal.model.WorkoutAndMealPlanDraft;
import com.jaxon.smart_gym.agent.internal.model.WorkoutMealLink;
import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementResolution;
import com.jaxon.smart_gym.agent.internal.model.WorkoutTaskState;
import com.jaxon.smart_gym.agent.internal.gateway.AgentQaModelGateway;
import com.jaxon.smart_gym.agent.internal.model.AgentToolExecutionContext;
import com.jaxon.smart_gym.agent.internal.model.ExercisePreferenceDraft;
import com.jaxon.smart_gym.agent.internal.prompt.AgentPromptBuilder;
import com.jaxon.smart_gym.common.exception.BusinessException;

@Service
@RequiredArgsConstructor
public class AgentRunOrchestrator {

    private final RefreshTokenService refreshTokenService;

    private static final Logger log = LoggerFactory.getLogger(AgentRunOrchestrator.class);

    private final AgentRunTransactionService transactionService;
    private final AgentPromptBuilder promptBuilder;
    private final AgentQaModelGateway agentQaModelGateway;
    private final HealthCoachContextLoader contextLoader;
    private final AgentConversationHistoryLoader historyLoader;
    private final AgentIntentClassifier intentClassifier;
    private final WorkoutPlanRequirementsResolver workoutRequirementsResolver;
    private final WorkoutExerciseCandidateLoader workoutCandidateLoader;
    private final WorkoutPlanDraftGenerator workoutDraftGenerator;
    private final WorkoutPlanDraftValidator workoutDraftValidator;
    private final AgentTaskRunner taskRunner;
    private final WorkoutTaskStateStore workoutTaskStateStore;
    private final MealRecordPreviewService mealRecordPreviewService;
    private final AgentMealPlanDraftService mealPlanDraftService;
    private final KnowledgeRetriever knowledgeRetriever;
    private final WorkoutAdjustmentService workoutAdjustments;
    private final ExercisePreferencePreviewService exercisePreferencePreviews;
    private final WorkoutPlanRevisionService workoutRevisions;
    private final WorkoutRevisionResolver workoutRevisionResolver;

    /**
     * 普通调用入口：创建 Run 后执行，不输出 SSE。
     */
    @Transactional(propagation = Propagation.NEVER)
    public AgentRunExecutionResponse execute(
            Long userId,
            String conversationId,
            SendMessageRequest request) {

        AgentRunStartResult started = transactionService.start(
                userId,
                conversationId,
                request);

        if (!started.created()) {
            return transactionService.replay(
                    userId,
                    started.run().getId());
        }

        AgentRunExecutionResponse response = taskRunner.run(
                started.run().getId(),
                execution -> executeStarted(
                        execution,
                        AgentRunEventSink.NOOP));

        // 扫描器可能先认领成功，此时同步入口只能查询原 Run。
        return response != null
                ? response
                : transactionService.replay(
                        userId,
                        started.run().getId());
    }

    /**
     * 流式调用入口：Run 已由请求线程创建，这里不能再调用 start()。
     */
    @Transactional(propagation = Propagation.NEVER)
    public AgentRunExecutionResponse executeStarted(
            AgentTaskExecution execution,
            AgentRunEventSink events) {

        Long userId = execution.lease().userId();

        AgentRun run = execution.run();

        SendMessageRequest request = execution.request();

        String executionToken = execution.lease().token();

        String currentNode = "LOAD_CONTEXT";
        long nodeStartedNanos = System.nanoTime();

        try {
            // 1. 校验轻量请求参数，并准备会话历史。
            events.send(
                    "status",
                    new AgentRunEventSink.Status(
                            run.getId(),
                            "load_context",
                            "正在读取会话历史"));

            LocalDate targetDate = resolveTargetDate(request);
            String timezone = resolveTimezone(request);

            var revision = request.context() == null
                    ? null
                    : request.context().workoutRevision();

            var adjustment = request.context() == null ? null : request.context().workoutAdjustment();
            WorkoutTaskState.Context restoredTaskContext = null;
            if (revision == null && adjustment == null) {
                currentNode = "LOAD_WORKOUT_TASK_STATE";
                nodeStartedNanos = System.nanoTime();
                restoredTaskContext = workoutTaskStateStore.load(userId, run.getConversationId(),
                        run.getId(), run.getRequestMessageId());
                revision = WorkoutTaskStateStore.pendingRevision(restoredTaskContext.previous());
            }

            if (revision != null) {
                currentNode = "PREPARE_WORKOUT_REVISION";
                nodeStartedNanos = System.nanoTime();

                return executeWorkoutRevision(
                        userId,
                        run,
                        request,
                        executionToken,
                        targetDate,
                        timezone,
                        revision,
                        events);
            }

            if (adjustment != null) {
                currentNode = "PREPARE_WORKOUT_ADJUSTMENT";
                nodeStartedNanos = System.nanoTime();

                LocalDate submittedDate = run.getCreatedAt()
                        .toInstant(ZoneOffset.UTC)
                        .atZone(ZoneId.of(timezone))
                        .toLocalDate();

                return executeWorkoutAdjustment(
                        userId, run.getId(), executionToken,
                        adjustment, submittedDate, timezone, events);
            }

            currentNode = "LOAD_CONTEXT";
            nodeStartedNanos = System.nanoTime();
            AgentHistoryWindow historyWindow = historyLoader.loadWindow(
                    userId,
                    run.getConversationId(),
                    run.getId(),
                    run.getRequestMessageId());

            List<AgentChatMessage> history = historyWindow.messages();

            transactionService.contextLoaded(
                    userId,
                    run.getId(),
                    historyWindow,
                    elapsedMs(nodeStartedNanos),
                    executionToken);

            currentNode = "LOAD_WORKOUT_TASK_STATE";
            nodeStartedNanos = System.nanoTime();

            WorkoutTaskState.Context workoutTaskContext = restoredTaskContext != null ? restoredTaskContext
                    : workoutTaskStateStore.load(userId, run.getConversationId(), run.getId(), run.getRequestMessageId());

            transactionService.nodeSucceeded(
                    userId,
                    run.getId(),
                    "LOAD_WORKOUT_TASK_STATE",
                    Map.of(
                            "loaded", workoutTaskContext.previous() != null,
                            "stateVersion", workoutTaskContext.expectedVersion()),
                    elapsedMs(nodeStartedNanos),
                    executionToken);

            // 2. 使用当前问题和历史识别任务及数据需求。
            currentNode = "INTENT_DETECTION";
            nodeStartedNanos = System.nanoTime();

            events.send(
                    "status",
                    new AgentRunEventSink.Status(
                            run.getId(),
                            "intent_detection",
                            "正在识别你的需求"));

            var promptVersion = transactionService.pinIntentPrompt(userId, run.getId(), executionToken);
            AgentIntentDecision decision = intentClassifier.classify(
                    request.content(),
                    history,
                    workoutTaskContext.previous(),
                    promptVersion);

            int detectionDurationMs = elapsedMs(nodeStartedNanos);

            // 3. 短事务保存分类结果。
            currentNode = "SAVE_INTENT_RESULT";
            nodeStartedNanos = System.nanoTime();

            transactionService.intentDetected(
                    userId,
                    run.getId(),
                    decision,
                    detectionDurationMs,
                    executionToken);

            // 4. 只有当前分支确实需要时，才读取健康上下文。
            HealthCoachContext healthContext = null;

            if (requiresHealthContext(decision)) {
                currentNode = "LOAD_HEALTH_CONTEXT";
                nodeStartedNanos = System.nanoTime();

                events.send(
                        "status",
                        new AgentRunEventSink.Status(
                                run.getId(),
                                "load_health_context",
                                "正在读取本次任务需要的用户资料"));

                healthContext = contextLoader.load(
                        userId,
                        targetDate,
                        timezone);

                if (healthContext == null) {
                    throw new IllegalStateException(
                            "用户健康上下文加载失败");
                }

                // 仅记录加载阶段，不把健康资料全文写进步骤日志。
                transactionService.nodeSucceeded(
                        userId,
                        run.getId(),
                        "LOAD_HEALTH_CONTEXT",
                        Map.of("loaded", true),
                        elapsedMs(nodeStartedNanos),
                        executionToken);
            }

            String assistantContent;
            boolean alreadyStreamed;

            WorkoutTaskState.Update pendingTaskUpdate = null;
            MealRecordPreviewService.Pending pendingMeal = null;

            List<KnowledgeSourceRef> knowledgeSources = List.of();

            // 4. 根据分类结果准备回复。
            if (decision.needsClarification()) {
                currentNode = "PREPARE_CLARIFICATION";
                nodeStartedNanos = System.nanoTime();

                events.send(
                        "status",
                        new AgentRunEventSink.Status(
                                run.getId(),
                                "prepare_clarification",
                                "正在准备澄清问题"));

                assistantContent = decision.clarificationQuestion();

                alreadyStreamed = false;
            } else if (decision.intent() == AgentIntent.FITNESS_QA) {
                currentNode = "GENERATE_ANSWER";
                nodeStartedNanos = System.nanoTime();

                events.send(
                        "status",
                        new AgentRunEventSink.Status(
                                run.getId(),
                                "generate_answer",
                                "正在生成回复"));

                AgentPrompt prompt = promptBuilder.build(
                        request.content(), healthContext, history);

                if (decision.qaContextRequirement() == QaContextRequirement.NONE) {
                    var hits = knowledgeRetriever.findForQuestion(request.content());
                    prompt = KnowledgeRetriever.Hit.addEvidence(prompt, hits);
                    knowledgeSources = hits.stream()
                            .collect(java.util.stream.Collectors.toMap(
                                    hit -> hit.source().documentId(),
                                    KnowledgeRetriever.Hit::source,
                                    (first, duplicate) -> first,
                                    java.util.LinkedHashMap::new))
                            .values().stream().toList();
                }

                assistantContent = generateAnswer(
                        execution,
                        prompt,
                        decision.qaContextRequirement(),
                        events);

                alreadyStreamed = true;
            } else if (decision.intent() == AgentIntent.AVOID_EXERCISE) {
                currentNode = "MATCH_AVOIDED_EXERCISE";
                nodeStartedNanos = System.nanoTime();

                var result = exercisePreferencePreviews.prepare(decision.exerciseName());

                if (result instanceof ExercisePreferencePreviewService.Resolved match) {
                    currentNode = "SAVE_EXERCISE_PREFERENCE_DRAFT";

                    var draft = new ExercisePreferenceDraft(
                            match.exerciseId(),
                            match.exerciseName());

                    return transactionService.exercisePreferenceDraftPrepared(
                            userId, run.getId(), draft, executionToken);
                }

                assistantContent = ((ExercisePreferencePreviewService.NeedsClarification) result)
                        .message();
                alreadyStreamed = false;

            } else if (decision.intent() == AgentIntent.MEAL_PLAN) {
                currentNode = "PREPARE_MEAL_PLAN";
                nodeStartedNanos = System.nanoTime();
                events.send("status", new AgentRunEventSink.Status(
                        run.getId(), "prepare_meal_plan", "正在安排三餐并计算营养"));
                var result = mealPlanDraftService.prepare(userId, request.content(),
                        mealReferenceDate(request, run, targetDate, timezone));
                if (result instanceof AgentMealPlanDraftService.Ready ready) {
                    currentNode = "SAVE_MEAL_PLAN_DRAFT";
                    nodeStartedNanos = System.nanoTime();
                    return transactionService.mealPlanDraftPrepared(userId, run.getId(),
                            ready.draft(), ready.link(), executionToken);
                }
                assistantContent = ((AgentMealPlanDraftService.NeedsInput) result).message();
                alreadyStreamed = false;
            } else if (decision.intent() == AgentIntent.MEAL_RECORD) {
                currentNode = "PREPARE_MEAL_RECORD_PREVIEW";
                nodeStartedNanos = System.nanoTime();

                events.send("status", new AgentRunEventSink.Status(
                        run.getId(),
                        "prepare_meal_record_preview",
                        "正在匹配食物并计算营养"));

                ZoneId zone = ZoneId.of(timezone);
                var submittedAt = run.getCreatedAt().toInstant(ZoneOffset.UTC);
                var requestContext = request.context();

                LocalDate mealReferenceDate = requestContext != null
                        && requestContext.date() != null
                        && !requestContext.date().isBlank()
                                ? targetDate
                                : submittedAt.atZone(zone).toLocalDate();

                var previousMeal = mealRecordPreviewService.loadPending(userId, run.getConversationId(),
                        run.getId(), run.getRequestMessageId());
                var result = previousMeal == null
                        ? mealRecordPreviewService.prepare(request.content(), mealReferenceDate, zone, submittedAt)
                        : mealRecordPreviewService.prepare(request.content(), mealReferenceDate, zone, submittedAt, previousMeal);

                if (result instanceof MealRecordPreviewService.Ready ready) {
                    currentNode = "SAVE_MEAL_RECORD_DRAFT";
                    nodeStartedNanos = System.nanoTime();
                    return transactionService.mealDraftPrepared(
                            userId, run.getId(), ready.draft(), executionToken);
                }

                var missingMeal = (MealRecordPreviewService.NeedsClarification) result;
                assistantContent = missingMeal.message();
                pendingMeal = missingMeal.pending();
                alreadyStreamed = false;
            } else if (isTrainingPlanIntent(decision.intent())) {
                // A. 解析并合并本次训练条件。
                currentNode = "RESOLVE_WORKOUT_REQUIREMENTS";
                nodeStartedNanos = System.nanoTime();

                events.send(
                        "status",
                        new AgentRunEventSink.Status(
                                run.getId(),
                                "resolve_workout_requirements",
                                "正在确认训练条件"));

                WorkoutTaskState.Turn taskTurn = workoutRequirementsResolver.resolveTask(
                        request.content(),
                        history,
                        healthContext,
                        workoutTaskContext);

                WorkoutRequirementResolution resolution = taskTurn.resolution();

                pendingTaskUpdate = taskTurn.update();
                WorkoutTaskState.JointMealRequest mealRequest = null;
                if (decision.intent() == AgentIntent.WORKOUT_AND_MEAL_PLAN) {
                    var previous = workoutTaskContext.previous();
                    var previousMealRequest = previous != null
                            && previous.taskId().equals(taskTurn.update().next().taskId())
                                    ? previous.jointMealRequest()
                                    : null;
                    mealRequest = AgentMealPlanDraftService.resolveJointRequest(request.content(),
                            mealReferenceDate(request, run, targetDate, timezone),
                            previousMealRequest);
                    pendingTaskUpdate = new WorkoutTaskState.Update(workoutTaskContext,
                            taskTurn.update().next().withJointMealRequest(mealRequest));
                }

                int requirementsDurationMs = elapsedMs(nodeStartedNanos);

                currentNode = "SAVE_WORKOUT_REQUIREMENTS_RESULT";
                nodeStartedNanos = System.nanoTime();

                transactionService.nodeSucceeded(userId, run.getId(),
                        "RESOLVE_WORKOUT_REQUIREMENTS", resolution,
                        requirementsDurationMs, executionToken);

                if (mealRequest != null && mealRequest.needsDate() && resolution.ready()) {
                    currentNode = "PREPARE_JOINT_MEAL_DATE_QUESTION";
                    nodeStartedNanos = System.nanoTime();
                    assistantContent = "联合计划一次安排一天三餐。请告诉我三餐要安排在哪一天，可以回复今天、明天、后天或具体日期。";
                    alreadyStreamed = false;
                } else if (!resolution.ready()) {
                    /*
                     * 用户条件不完整属于正常业务结果。
                     * 交给后面的公共回复保存流程：
                     * 保存澄清消息，然后结束本次 Run。
                     */
                    currentNode = "PREPARE_WORKOUT_CLARIFICATION";
                    nodeStartedNanos = System.nanoTime();

                    assistantContent = resolution.clarificationQuestion();

                    alreadyStreamed = false;
                } else {
                    // B. 从真实动作目录准备候选。
                    currentNode = "LOAD_WORKOUT_CANDIDATES";
                    nodeStartedNanos = System.nanoTime();

                    events.send(
                            "status",
                            new AgentRunEventSink.Status(
                                    run.getId(),
                                    "load_workout_candidates",
                                    "正在筛选可用动作"));

                    WorkoutCandidateSelection selection = workoutCandidateLoader.load(healthContext,
                            resolution.requirements());

                    int candidatesDurationMs = elapsedMs(nodeStartedNanos);

                    currentNode = "SAVE_WORKOUT_CANDIDATES_RESULT";
                    nodeStartedNanos = System.nanoTime();

                    transactionService.nodeSucceeded(userId, run.getId(),
                            "LOAD_WORKOUT_CANDIDATES", selection,
                            candidatesDurationMs, executionToken);

                    if (selection.status() != WorkoutCandidateSelection.Status.READY) {

                        /*
                         * NEEDS_CLARIFICATION、NO_CANDIDATES、
                         * REQUIRES_REVIEW 都不继续调用生成器。
                         */
                        currentNode = "PREPARE_WORKOUT_UNAVAILABLE_REPLY";
                        nodeStartedNanos = System.nanoTime();

                        assistantContent = selection.message();

                        if (assistantContent == null
                                || assistantContent.isBlank()) {
                            throw new IllegalStateException("候选不可用时必须提供说明");
                        }
                        alreadyStreamed = false;
                    } else {
                        // C. 调用模型，生成并校验草稿。
                        currentNode = "GENERATE_WORKOUT_DRAFT";
                        nodeStartedNanos = System.nanoTime();

                        events.send(
                                "status",
                                new AgentRunEventSink.Status(
                                        run.getId(),
                                        "generate_workout_draft",
                                        "正在生成训练计划草稿"));

                        WorkoutPlanDraft generatedDraft = workoutDraftGenerator.generate(
                                request.content(),
                                List.of(),
                                healthContext,
                                resolution.requirements(),
                                selection.candidates());

                        int generateDurationMs = elapsedMs(nodeStartedNanos);

                        currentNode = "SAVE_WORKOUT_GENERATION_RESULT";
                        nodeStartedNanos = System.nanoTime();

                        transactionService.nodeSucceeded(userId, run.getId(),
                                "GENERATE_WORKOUT_DRAFT", generatedDraft,
                                generateDurationMs, executionToken);

                        // D. 合并服务端假设，再校验最终保存对象。
                        currentNode = "FINALIZE_WORKOUT_DRAFT";
                        nodeStartedNanos = System.nanoTime();

                        WorkoutPlanDraft finalDraft = finalizeWorkoutDraft(
                                generatedDraft,
                                resolution,
                                selection.candidates());

                        int finalizeDurationMs = elapsedMs(nodeStartedNanos);

                        currentNode = "SAVE_WORKOUT_FINALIZATION_RESULT";
                        nodeStartedNanos = System.nanoTime();

                        transactionService.nodeSucceeded(
                                userId,
                                run.getId(),
                                "FINALIZE_WORKOUT_DRAFT",
                                finalDraft,
                                finalizeDurationMs,
                                executionToken);

                        if (mealRequest != null) {
                            currentNode = "PREPARE_LINKED_MEAL_PLAN";
                            nodeStartedNanos = System.nanoTime();
                            events.send("status", new AgentRunEventSink.Status(run.getId(),
                                    "prepare_linked_meal_plan", "正在按当天训练安排生成三餐"));
                            var date = mealRequest.date() == null
                                    ? finalDraft.workoutPlan().startsOn()
                                    : mealRequest.date();
                            var link = WorkoutMealLink.forDate(finalDraft.workoutPlan(),
                                    date);
                            String mealContent = mealRequest.originalContent();
                            if (!mealContent.equals(request.content())) {
                                mealContent += "\n本轮补充：" + request.content();
                            }
                            var result = mealPlanDraftService.prepareLinked(userId,
                                    mealContent, link);
                            if (result instanceof AgentMealPlanDraftService.Ready ready) {
                                currentNode = "SAVE_WORKOUT_AND_MEAL_DRAFT";
                                nodeStartedNanos = System.nanoTime();
                                return transactionService.jointDraftPrepared(userId,
                                        run.getId(),
                                        new WorkoutAndMealPlanDraft(finalDraft,
                                                ready.draft(), link),
                                        executionToken,
                                        // The joint request is no longer
                                        // pending once its combined preview is
                                        // published.
                                        taskTurn.update());
                            }
                            assistantContent = ((AgentMealPlanDraftService.NeedsInput) result)
                                    .message();
                            alreadyStreamed = false;
                        } else {
                            // E. 用短事务保存草稿、消息和待确认状态。
                            currentNode = "SAVE_WORKOUT_DRAFT";
                            nodeStartedNanos = System.nanoTime();

                            events.send(
                                    "status",
                                    new AgentRunEventSink.Status(
                                            run.getId(),
                                            "save_workout_draft",
                                            "正在保存训练计划草稿"));

                            /*
                             * 这里直接返回。
                             *
                             * 不能继续走方法后面的 transactionService.complete()，
                             * 否则 WAITING_CONFIRMATION 会被错误地当成普通完成。
                             */
                            return transactionService.draftPrepared(
                                    userId,
                                    run.getId(),
                                    finalDraft,
                                    executionToken,
                                    pendingTaskUpdate);
                        }
                    }

                }

            } else {
                throw new IllegalStateException("未处理的 Agent 意图：" + decision.intent());
            }

            // 保存真正执行过的回复准备节点。
            String replyNode = currentNode;
            int replyDurationMs = elapsedMs(nodeStartedNanos);

            currentNode = "SAVE_REPLY_RESULT";
            nodeStartedNanos = System.nanoTime();

            transactionService.replyPrepared(
                    userId,
                    run.getId(),
                    replyNode,
                    request.content(),
                    assistantContent,
                    replyDurationMs,
                    executionToken);

            // 5. 短事务保存最终消息并结束 Run。
            currentNode = "SAVE_ASSISTANT_MESSAGE";
            nodeStartedNanos = System.nanoTime();

            events.send(
                    "status",
                    new AgentRunEventSink.Status(
                            run.getId(),
                            "save_assistant_message",
                            "正在保存回复"));

            AgentRunExecutionResponse response = pendingMeal != null
                    ? transactionService.completeMealClarification(userId, run.getId(), assistantContent, executionToken, pendingMeal)
                    : knowledgeSources.isEmpty()
                    ? transactionService.complete(userId, run.getId(), assistantContent,
                            executionToken, pendingTaskUpdate)
                    : transactionService.completeWithSources(userId, run.getId(), assistantContent,
                            executionToken, knowledgeSources);

            // 问答分支已经逐片输出；一次性回复等完成事务提交后再发送。
            // 保存失败或任务版本冲突时，不展示实际已回滚的澄清文本。
            if (!alreadyStreamed) {
                events.send(
                        "token",
                        new AgentRunEventSink.Token(
                                run.getId(),
                                assistantContent));
            }

            return response;

        } catch (

        AgentExecutionLostException lost) {
            throw lost;
        } catch (RuntimeException executionError) {

            BusinessException normalizedError = normalizeExecutionError(executionError, currentNode);

            // 先清除真实中断标记，使失败事务有机会执行，结束后恢复。
            boolean interrupted = Thread.interrupted();
            try {
                transactionService.fail(
                        userId,
                        run.getId(),
                        currentNode,
                        normalizedError.getCode(),
                        normalizedError.getMessage(),
                        elapsedMs(nodeStartedNanos),
                        executionToken);

            } catch (RuntimeException persistenceError) {
                if (persistenceError != executionError) {
                    executionError.addSuppressed(
                            persistenceError);
                }

                log.error(
                        "Failed to persist Agent failure, runId={}",
                        run.getId(),
                        persistenceError);
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }

            log.error(
                    "Agent execution failed, userId={}, runId={}, node={}, code={}",
                    userId,
                    run.getId(),
                    currentNode,
                    normalizedError.getCode(),
                    executionError);

            // normalizedError 可能就是原始 BusinessException，不能给它设置自身为 cause。
            BusinessException responseError = new BusinessException(
                    normalizedError.getCode(),
                    normalizedError.getMessage(),
                    normalizedError.getStatus());
            responseError.initCause(executionError);
            throw responseError;
        }
    }

    private AgentRunExecutionResponse executeWorkoutAdjustment(
            Long userId,
            String runId,
            String token,
            SendMessageRequest.WorkoutAdjustmentRef ref,
            LocalDate date,
            String timezone,
            AgentRunEventSink events) {

        events.send("status", new AgentRunEventSink.Status(
                runId, "prepare_workout_adjustment", "正在核对训练记录和反馈"));

        var source = workoutAdjustments.loadSource(userId, ref, date);
        var requirements = workoutAdjustments.requirements(source);

        transactionService.intentDetected(userId, runId,
                new AgentIntentDecision(AgentIntent.WORKOUT_PLAN, false, null, null),
                0, token);

        var health = contextLoader.load(userId, date, timezone);
        var exerciseIds = source.plan().days().stream()
                .flatMap(day -> day.exercises().stream())
                .map(row -> row.exerciseId())
                .distinct().toList();

        if (exerciseIds.isEmpty()) {
            throw new BusinessException("WORKOUT_ADJUSTMENT_UNAVAILABLE",
                    "原计划没有可复核的动作", HttpStatus.CONFLICT);
        }

        var recheck = workoutAdjustments.recheckCandidates(health, requirements, exerciseIds);

        if (!recheck.allEligible()) {
            throw new BusinessException("WORKOUT_ADJUSTMENT_UNAVAILABLE",
                    "原计划的部分动作已不符合当前条件，请检查档案和器械",
                    HttpStatus.CONFLICT);
        }

        var candidates = new WorkoutCandidateSelection(
                WorkoutCandidateSelection.Status.READY,
                recheck.candidates(), List.of(), null);

        var draft = workoutAdjustments.buildDraft(source);

        workoutDraftValidator.validate(
                draft.asTrainingDraft(), requirements, candidates.candidates());

        transactionService.nodeSucceeded(userId, runId,
                "RESOLVE_WORKOUT_REQUIREMENTS",
                WorkoutRequirementResolution.ready(requirements, List.of()), 0, token);

        transactionService.nodeSucceeded(userId, runId,
                "LOAD_WORKOUT_CANDIDATES", candidates, 0, token);

        return transactionService.adjustmentDraftPrepared(userId, runId, draft, token);
    }

    private LocalDate mealReferenceDate(SendMessageRequest request, AgentRun run, LocalDate targetDate,
            String timezone) {
        var context = request.context();
        if (context != null && context.date() != null && !context.date().isBlank()) {
            return targetDate;
        }
        return run.getCreatedAt().toInstant(ZoneOffset.UTC).atZone(ZoneId.of(timezone)).toLocalDate();
    }

    private LocalDate resolveTargetDate(SendMessageRequest request) {
        SendMessageRequest.MessageContext context = request.context();

        if (context == null || context.date() == null || context.date().isBlank()) {
            return LocalDate.now(ZoneOffset.UTC);
        }

        try {
            return LocalDate.parse(context.date());
        } catch (DateTimeException exception) {
            throw new BusinessException(
                    "VALIDATION_ERROR",
                    "context.date 格式不正确，应为 yyyy-MM-dd",
                    HttpStatus.UNPROCESSABLE_CONTENT);
        }
    }

    private String resolveTimezone(SendMessageRequest request) {
        SendMessageRequest.MessageContext context = request.context();

        String timezone = context == null
                || context.timezone() == null
                || context.timezone().isBlank()
                        ? "UTC"
                        : context.timezone();

        try {
            return ZoneId.of(timezone).getId();
        } catch (DateTimeException exception) {
            throw new BusinessException(
                    "INVALID_TIMEZONE",
                    "时区格式无效：" + timezone,
                    HttpStatus.UNPROCESSABLE_CONTENT);
        }
    }

    private int elapsedMs(long startedNanos) {
        long elapsed = (System.nanoTime() - startedNanos) / 1_000_000L;

        return (int) Math.min(
                Integer.MAX_VALUE,
                Math.max(0L, elapsed));
    }

    private BusinessException normalizeExecutionError(
            RuntimeException executionError,
            String currentNode) {
        // 已经归一化的业务异常保留原有错误码。
        if (executionError instanceof BusinessException business) {
            return business;
        }

        // 两个会调用模型的节点使用模型异常翻译。
        if ("GENERATE_ANSWER".equals(currentNode)
                || "INTENT_DETECTION".equals(currentNode)
                || "RESOLVE_WORKOUT_REQUIREMENTS".equals(currentNode)
                || "GENERATE_WORKOUT_DRAFT".equals(currentNode)) {

            return AgentModelErrors.translate(
                    executionError);
        }

        return new BusinessException(
                "AGENT_EXECUTION_FAILED",
                "Agent 执行失败，请稍后重试",
                HttpStatus.INTERNAL_SERVER_ERROR);
    }

    private String generateAnswer(
            AgentTaskExecution execution,
            AgentPrompt prompt,
            QaContextRequirement requirement,
            AgentRunEventSink events) {

        AgentRun run = execution.run();

        AgentToolExecutionContext toolContext = requirement.allowsAnyTool()
                ? AgentToolExecutionContext.from(execution)
                : null;

        StringBuilder content = new StringBuilder();

        agentQaModelGateway.stream(
                prompt,
                requirement,
                toolContext,
                events)
                .doOnNext(chunk -> {

                    if (chunk == null
                            || chunk.content() == null
                            || chunk.content().isEmpty()) {
                        return;
                    }

                    // 保留换行和空格。
                    content.append(chunk.content());

                    events.send(
                            "token",
                            new AgentRunEventSink.Token(
                                    run.getId(),
                                    chunk.content()));
                })
                .blockLast(Duration.ofMinutes(2));

        String result = content.toString();

        if (result.isBlank()) {
            throw new BusinessException(
                    "AGENT_OUTPUT_INVALID",
                    "Agent 未返回有效内容",
                    HttpStatus.BAD_GATEWAY);
        }

        return result;
    }

    /**
     * 训练计划分支仍然提前加载完整健康上下文。
     *
     * FITNESS_QA 改为通过本轮工具按需读取资料。
     * 通用澄清分支不加载。
     */
    private boolean requiresHealthContext(
            AgentIntentDecision decision) {

        return !decision.needsClarification()
                && isTrainingPlanIntent(decision.intent());
    }

    private boolean isTrainingPlanIntent(AgentIntent intent) {
        return intent == AgentIntent.WORKOUT_PLAN || intent == AgentIntent.WORKOUT_AND_MEAL_PLAN;
    }

    /**
     * 服务端采用的默认条件必须保留在最终草稿说明中。
     *
     * 先放服务端说明，再放模型说明，保持稳定顺序并去重。
     */
    private WorkoutPlanDraft finalizeWorkoutDraft(
            WorkoutPlanDraft generatedDraft,
            WorkoutRequirementResolution resolution,
            List<WorkoutExerciseCandidate> candidates) {

        LinkedHashSet<String> mergedAssumptions = new LinkedHashSet<>();

        mergedAssumptions.addAll(
                resolution.assumptions());

        mergedAssumptions.addAll(
                generatedDraft.assumptions());

        WorkoutPlanDraft finalDraft = new WorkoutPlanDraft(
                generatedDraft.workoutPlan(),
                List.copyOf(generatedDraft.warnings()),
                List.copyOf(mergedAssumptions));

        /*
         * 合并以后必须重新校验。
         *
         * 如果合并结果超过当前契约的 10 条限制，
         * 返回输出校验错误，不静默删除说明。
         */
        workoutDraftValidator.validate(
                finalDraft,
                resolution.requirements(),
                candidates);

        return finalDraft;
    }

    private AgentRunExecutionResponse executeWorkoutRevision(
            Long userId,
            AgentRun run,
            SendMessageRequest request,
            String token,
            LocalDate date,
            String timezone,
            SendMessageRequest.WorkoutRevisionRef revision,
            AgentRunEventSink events) {

        String runId = run.getId();

        events.send(
                "status",
                new AgentRunEventSink.Status(
                        runId,
                        "prepare_workout_revision",
                        "正在读取原计划并解析调整要求"));

        var source = workoutRevisions.loadSource(
                userId,
                revision);

        var taskContext = workoutTaskStateStore.load(
                userId,
                run.getConversationId(),
                runId,
                run.getRequestMessageId());

        transactionService.intentDetected(
                userId,
                runId,
                new AgentIntentDecision(
                        AgentIntent.WORKOUT_PLAN,
                        false,
                        null,
                        null),
                0,
                token);

        var turn = workoutRevisionResolver.resolve(
                source,
                taskContext,
                request.content());

        if (!turn.ready()) {
            // 有澄清状态时，与 Assistant 回复在同一事务提交。
            var response = transactionService.complete(
                    userId,
                    runId,
                    turn.reply(),
                    token,
                    turn.update());
            // 提交成功后再输出，避免显示实际已回滚的回复。
            events.send("token", new AgentRunEventSink.Token(runId, response.content()));
            return response;
        }

        var draft = turn.draft();

        var requirements = workoutRevisions.requirements(userId, draft);

        var health = contextLoader.load(userId, date, timezone);

        var exerciseIds = draft.workoutPlan().days().stream()
                .flatMap(day -> day.exercises().stream())
                .map(row -> row.exerciseId())
                .distinct()
                .toList();

        var recheck = workoutRevisions.recheckCandidates(
                health,
                requirements,
                exerciseIds);

        if (!recheck.allEligible()) {
            throw new BusinessException(
                    "WORKOUT_REVISION_UNAVAILABLE",
                    revisionRecheckFailure(recheck),
                    HttpStatus.CONFLICT);
        }

        var selection = new WorkoutCandidateSelection(
                WorkoutCandidateSelection.Status.READY,
                recheck.candidates(),
                List.of(),
                null);

        workoutDraftValidator.validate(
                draft.asTrainingDraft(),
                requirements,
                selection.candidates());

        // 现有确认流程会读取这两个步骤的结果。
        transactionService.nodeSucceeded(
                userId,
                runId,
                "RESOLVE_WORKOUT_REQUIREMENTS",
                WorkoutRequirementResolution.ready(
                        requirements,
                        List.of()),
                0,
                token);

        transactionService.nodeSucceeded(
                userId,
                runId,
                "LOAD_WORKOUT_CANDIDATES",
                selection,
                0,
                token);

        return transactionService.revisionDraftPrepared(
                userId,
                runId,
                draft,
                token,
                turn.update());
    }

    private String revisionRecheckFailure(WorkoutExerciseRecheckResult recheck) {
        if (recheck.status() == WorkoutExerciseRecheckResult.Status.CONTEXT_NOT_READY) {
            return "暂时无法调整：" + recheck.message();
        }
        String details = recheck.excluded().stream()
                .limit(5)
                .map(item -> "动作 " + item.exerciseId() + "：" + item.reason())
                .collect(java.util.stream.Collectors.joining("；"));
        String message = "原计划部分动作不符合当前条件：" + details;
        return message.length() > 900 ? message.substring(0, 900) + "…" : message;
    }

}
