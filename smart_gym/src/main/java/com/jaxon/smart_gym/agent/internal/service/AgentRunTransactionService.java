package com.jaxon.smart_gym.agent.internal.service;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.agent.internal.domain.AgentConfirmationStatus;
import com.jaxon.smart_gym.agent.internal.domain.AgentDraftType;
import com.jaxon.smart_gym.agent.internal.domain.AgentRunStatus;
import com.jaxon.smart_gym.agent.internal.domain.AgentStepStatus;
import com.jaxon.smart_gym.agent.internal.dto.KnowledgeSourceRef;
import com.jaxon.smart_gym.agent.internal.dto.AgentRunDetailResponse;
import com.jaxon.smart_gym.agent.internal.dto.AgentRunExecutionResponse;
import com.jaxon.smart_gym.agent.internal.dto.SendMessageRequest;
import com.jaxon.smart_gym.agent.internal.entity.AgentMessage;
import com.jaxon.smart_gym.agent.internal.entity.AgentRun;
import com.jaxon.smart_gym.agent.internal.model.AgentHistoryWindow;
import com.jaxon.smart_gym.agent.internal.model.AgentIntentDecision;
import com.jaxon.smart_gym.agent.internal.model.AgentIntentPromptVersion;
import com.jaxon.smart_gym.agent.internal.model.ExercisePreferenceDraft;
import com.jaxon.smart_gym.agent.internal.model.WorkoutAdjustmentDraft;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanDraft;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRevisionDraft;
import com.jaxon.smart_gym.agent.internal.model.WorkoutAndMealPlanDraft;
import com.jaxon.smart_gym.agent.internal.model.WorkoutMealLink;
import com.jaxon.smart_gym.agent.internal.model.WorkoutTaskState;

import java.util.Objects;

import org.springframework.http.HttpStatus;

import com.jaxon.smart_gym.agent.internal.mapper.AgentRunMapper;
import com.jaxon.smart_gym.agent.internal.mapper.AgentToolCallMapper;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.nutrition.internal.dto.response.MealRecordDraft;
import com.jaxon.smart_gym.nutrition.internal.dto.response.MealPlanDraft;

import lombok.RequiredArgsConstructor;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class AgentRunTransactionService {

    private final AgentMessageService messageService;
    private final AgentRunService runService;
    private final JsonMapper jsonMapper;
    private final AgentRunMapper runMapper;
    private final AgentMessageRequestFingerprint requestFingerprint;
    private final AgentTaskService taskService;
    private final AgentExecutionGuard taskGuard;
    private final AgentToolCallMapper toolCallMapper;
    private final WorkoutTaskStateStore workoutTaskStateStore;

    @Transactional(timeout = 10)
    public AgentRunExecutionResponse revisionDraftPrepared(
            Long userId,
            String runId,
            WorkoutPlanRevisionDraft draft,
            String executionToken,
            WorkoutTaskState.Update taskUpdate) {

        return savePreparedDraft(
                userId,
                runId,
                AgentDraftType.WORKOUT_PLAN,
                draft,
                draft.revision().effectiveSaveMode() == WorkoutPlanRevisionDraft.SaveMode.UPDATE_DRAFT
                        ? "训练日调整已准备好，确认后更新原草稿。"
                        : "训练日调整草稿已生成，确认后另存为修订版，需要手动激活。",
                "SAVE_WORKOUT_DRAFT",
                executionToken,
                taskUpdate);
    }

    /**
     * Pins the selected version before any model call and reuses it if execution
     * resumes.
     */
    @Transactional(timeout = 10)
    public AgentIntentPromptVersion pinIntentPrompt(Long userId, String runId, String executionToken) {
        AgentRun run = taskGuard.lock(userId, runId, executionToken);
        Long pinnedId = run.getPromptVersionId();
        var version = runMapper.selectIntentPromptVersion(pinnedId);
        if (version == null) {
            throw new BusinessException("AGENT_INTENT_PROMPT_UNAVAILABLE", "意图分类提示词版本不可用",
                    HttpStatus.SERVICE_UNAVAILABLE);
        }
        if (pinnedId == null && runMapper.pinPromptVersion(userId, runId, version.id()) != 1) {
            throw new AgentExecutionLostException(runId);
        }
        return version;
    }

    /**
     * 分类完成后，保存意图和分类成功步骤。
     *
     * 模型调用在进入这个方法之前已经完成。
     */
    @Transactional(timeout = 10)
    public void intentDetected(
            Long userId,
            String runId,
            AgentIntentDecision decision,
            int durationMs,
            String executionToken) {

        taskGuard.lock(userId, runId, executionToken);

        runService.updateIntent(
                userId,
                runId,
                decision.intent());

        runService.appendStep(
                userId,
                runId,
                "INTENT_DETECTION",
                AgentStepStatus.SUCCESS,
                null,
                json(decision),
                durationMs);
    }

    /**
     * 记录当前分支已经准备好回复。
     *
     * node 根据实际分支传入：
     * GENERATE_ANSWER
     * PREPARE_CLARIFICATION
     * PREPARE_CAPABILITY_REPLY
     */
    @Transactional(timeout = 10)
    public void replyPrepared(
            Long userId,
            String runId,
            String node,
            String userContent,
            String assistantContent,
            int durationMs,
            String executionToken) {

        taskGuard.lock(userId, runId, executionToken);

        runService.appendStep(userId, runId, node, AgentStepStatus.SUCCESS,
                json(Map.of("content", userContent)),
                json(Map.of("content", assistantContent)), durationMs);

    }

    /**
     * 事务 A：
     * 保存用户消息、创建 Run、记录开始步骤。
     */
    @Transactional
    public AgentRunStartResult start(
            Long userId,
            String conversationId,
            SendMessageRequest request) {

        long startedNanos = System.nanoTime();

        // 参数校验和指纹计算不访问模型。
        String requestHash = requestFingerprint.hash(request);

        /*
         * 必须先验证归属并锁会话，再根据 clientMessageId 查询。
         * 不能让其他用户通过重试接口取得原 Run。
         */
        messageService.lockConversationForWrite(
                userId,
                conversationId);

        AgentMessage existing = messageService.findUserSubmissionForUpdate(
                conversationId,
                request.clientMessageId());

        if (existing != null) {
            return reuseExisting(
                    userId,
                    conversationId,
                    existing,
                    requestHash);
        }

        AgentMessage userMessage = messageService.saveUserMessage(
                userId,
                conversationId,
                request.content(),
                request.clientMessageId(),
                requestHash);

        AgentRun run = runService.createRun(
                userId,
                conversationId,
                userMessage.getId());

        /*
         * 让用户消息也能关联 Run。
         * 前端即使在助手消息保存之前刷新，也有机会从用户消息找到 Run。
         */
        messageService.bindUserMessageRun(
                userMessage.getId(),
                run.getId());

        runService.appendStep(
                userId,
                run.getId(),
                "SAVE_USER_MESSAGE",
                AgentStepStatus.SUCCESS,
                null,
                json(Map.of(
                        "messageId", userMessage.getId())),
                elapsedMs(startedNanos));

        taskService.enqueue(run, request);

        return AgentRunStartResult.created(run);
    }

    @Transactional(readOnly = true)
    public AgentRunExecutionResponse replay(
            Long userId,
            String runId) {

        // 复用现有 Run 归属检查。
        AgentRunDetailResponse detail = runService.getDetail(userId, runId);

        AgentMessage assistant = messageService.findAssistantMessage(
                userId,
                runId);

        return new AgentRunExecutionResponse(
                detail.runId(),
                detail.conversationId(),
                assistant == null ? null : assistant.getId(),
                detail.status(),
                assistant == null ? null : assistant.getContent(),
                detail);
    }

    /**
     * 记录会话历史已准备完成。
     *
     * LOAD_CONTEXT 沿用现有节点名称，
     * 其内容限定为会话历史。
     * 健康资料另由 LOAD_HEALTH_CONTEXT 阶段记录。
     */
    @Transactional(timeout = 10)
    public void contextLoaded(
            Long userId,
            String runId,
            AgentHistoryWindow historyWindow,
            int durationMs,
            String executionToken) {

        taskGuard.lock(
                userId,
                runId,
                executionToken);

        runService.appendStep(
                userId,
                runId,
                "LOAD_CONTEXT",
                AgentStepStatus.SUCCESS,
                null,
                json(Map.of(
                        "contextScope", "HISTORY",
                        "historyMessageCount",
                        historyWindow.messageCount(),
                        "historyCharacterCount",
                        historyWindow.characterCount(),
                        "candidateMessageCount",
                        historyWindow.candidateMessageCount(),
                        "discardedMessageCount",
                        historyWindow.discardedMessageCount(),
                        "candidateLimitReached",
                        historyWindow.candidateLimitReached(),
                        "messageLimitReached",
                        historyWindow.messageLimitReached(),
                        "characterLimitReached",
                        historyWindow.characterLimitReached())),
                durationMs);
    }

    /**
     * 记录当前分支已经准备好回复。
     *
     * node 根据实际分支传入：
     * GENERATE_ANSWER
     * PREPARE_CLARIFICATION
     * PREPARE_CAPABILITY_REPLY
     */

    /**
     * 事务 B：
     * 保存回复及成功步骤，最后更新 Run 状态。
     *
     * 任何一个数据库操作失败，这些操作一起回滚。
     */
    @Transactional(timeout = 10)
    public AgentRunExecutionResponse complete(
            Long userId,
            String runId,
            String assistantContent,
            String executionToken) {

        return complete(
                userId,
                runId,
                assistantContent,
                executionToken,
                null);
    }

    @Transactional(timeout = 10)
    public AgentRunExecutionResponse complete(
            Long userId,
            String runId,
            String assistantContent,
            String executionToken,
            WorkoutTaskState.Update taskUpdate) {
        return saveReply(userId, runId, assistantContent, executionToken, taskUpdate, List.of());
    }

    @Transactional(timeout = 10)
    public AgentRunExecutionResponse completeWithSources(
            Long userId,
            String runId,
            String assistantContent,
            String executionToken,
            List<KnowledgeSourceRef> sources) {
        return saveReply(userId, runId, assistantContent, executionToken, null, sources);
    }

    @Transactional(timeout = 10)
    public AgentRunExecutionResponse completeMealClarification(Long userId, String runId, String content,
            String executionToken, MealRecordPreviewService.Pending pending) {
        taskGuard.lock(userId, runId, executionToken);
        runService.appendStep(userId, runId, "MEAL_RECORD_PENDING", AgentStepStatus.SUCCESS,
                null, json(pending), 0);
        // 同一事务内保存追问和待补充数据；回滚、失租或失败 Run 不能被下一轮续接。
        return saveReply(userId, runId, content, executionToken, null, List.of());
    }

    private AgentRunExecutionResponse saveReply(
            Long userId,
            String runId,
            String assistantContent,
            String executionToken,
            WorkoutTaskState.Update taskUpdate,
            List<KnowledgeSourceRef> sources) {

        taskGuard.lock(userId, runId, executionToken);

        long saveStartedNanos = System.nanoTime();

        AgentRunDetailResponse before = runService.getDetail(userId, runId);

        AgentMessage assistantMessage = messageService.saveAssistantMessage(
                userId,
                before.conversationId(),
                runId,
                assistantContent);

        if (taskUpdate != null) {
            workoutTaskStateStore.publish(
                    userId,
                    runId,
                    executionToken,
                    taskUpdate,
                    assistantMessage);
        }

        runService.appendStep(
                userId,
                runId,
                "SAVE_ASSISTANT_MESSAGE",
                AgentStepStatus.SUCCESS,
                null,
                json(Map.of(
                        "messageId",
                        assistantMessage.getId())),
                elapsedMs(saveStartedNanos));

        runService.transition(userId, runId, AgentRunStatus.COMPLETED, sources);

        taskGuard.finish(
                userId,
                runId,
                executionToken,
                true);

        AgentRunDetailResponse detail = runService.getDetail(userId, runId);

        return new AgentRunExecutionResponse(
                runId,
                detail.conversationId(),
                assistantMessage.getId(),
                detail.status(),
                assistantContent,
                detail);
    }

    /**
     * 事务 C：
     * 保存失败步骤和 Run 的错误信息。
     */
    @Transactional(timeout = 10)
    public void fail(
            Long userId,
            String runId,
            String failedNode,
            String errorCode,
            String errorMessage,
            int durationMs,
            String executionToken) {

        taskGuard.lock(userId, runId, executionToken);

        toolCallMapper.interruptRunningOwned(userId, runId);

        runService.appendStep(
                userId,
                runId,
                failedNode,
                AgentStepStatus.FAILED,
                null,
                json(Map.of(
                        "errorCode", errorCode,
                        "errorMessage", errorMessage)),
                durationMs);

        runService.markFailed(
                userId,
                runId,
                errorCode,
                errorMessage);

        taskGuard.finish(
                userId,
                runId,
                executionToken,
                false);
    }

    /**
     * 记录已经在事务外执行成功的节点。
     *
     * 这里只保存结果，不调用模型。
     */
    @Transactional(timeout = 10)
    public void nodeSucceeded(
            Long userId,
            String runId,
            String node,
            Object output,
            int durationMs,
            String executionToken) {

        taskGuard.lock(userId, runId, executionToken);

        runService.appendStep(userId, runId, node, AgentStepStatus.SUCCESS,
                null, output == null ? null : json(output), durationMs);
    }

    /**
     * 同一个事务中：
     *
     * 1. 保存草稿和过期时间。
     * 2. 保存关联 Run 的 Assistant 消息。
     * 3. 记录保存成功步骤。
     * 4. 将 Run 转为 WAITING_CONFIRMATION。
     *
     * 任意数据库操作失败，整体回滚。
     */
    @Transactional(timeout = 10)
    public AgentRunExecutionResponse draftPrepared(
            Long userId,
            String runId,
            WorkoutPlanDraft draft,
            String executionToken) {

        return draftPrepared(
                userId,
                runId,
                draft,
                executionToken,
                null);
    }

    @Transactional(timeout = 10)
    public AgentRunExecutionResponse draftPrepared(
            Long userId,
            String runId,
            WorkoutPlanDraft draft,
            String executionToken,
            WorkoutTaskState.Update taskUpdate) {

        return savePreparedDraft(
                userId, runId, AgentDraftType.WORKOUT_PLAN, draft,
                "训练计划草稿已生成，请先查看预览。这份草稿尚未保存为正式训练计划。",
                "SAVE_WORKOUT_DRAFT", executionToken, taskUpdate);
    }

    @Transactional(timeout = 10)
    public AgentRunExecutionResponse adjustmentDraftPrepared(
            Long userId,
            String runId,
            WorkoutAdjustmentDraft draft,
            String executionToken) {

        return savePreparedDraft(
                userId, runId, AgentDraftType.WORKOUT_PLAN, draft,
                "根据这次训练反馈生成了调整草稿。请查看变化，再决定是否保存。",
                "SAVE_WORKOUT_DRAFT", executionToken, null);
    }

    @Transactional(timeout = 10)
    public AgentRunExecutionResponse exercisePreferenceDraftPrepared(
            Long userId,
            String runId,
            ExercisePreferenceDraft draft,
            String executionToken) {
        return savePreparedDraft(
                userId,
                runId,
                AgentDraftType.EXERCISE_PREFERENCE,
                Map.of("exercisePreference", draft),
                "已生成长期避开动作草稿：" + draft.exerciseName() + "。",
                "SAVE_EXERCISE_PREFERENCE_DRAFT",
                executionToken,
                null);
    }

    private AgentRunExecutionResponse savePreparedDraft(
            Long userId,
            String runId,
            AgentDraftType draftType,
            Object draft,
            String assistantContent,
            String saveStep,
            String executionToken,
            WorkoutTaskState.Update taskUpdate) {

        taskGuard.lock(userId, runId, executionToken);

        long saveStartedNanos = System.nanoTime();

        AgentRunDetailResponse before = runService.getDetail(userId, runId);

        OffsetDateTime expiresAt = OffsetDateTime
                .now(ZoneOffset.UTC)
                .truncatedTo(ChronoUnit.MILLIS)
                .plusMinutes(30);

        String draftJson = json(draft);

        runService.saveDraft(
                userId,
                runId,
                draftType,
                draftJson,
                AgentConfirmationStatus.PENDING,
                expiresAt);

        AgentMessage assistantMessage = messageService.saveAssistantMessage(
                userId,
                before.conversationId(),
                runId,
                assistantContent);

        if (taskUpdate != null) {
            workoutTaskStateStore.publish(
                    userId,
                    runId,
                    executionToken,
                    taskUpdate,
                    assistantMessage);
        }

        runService.appendStep(
                userId,
                runId,
                saveStep,
                AgentStepStatus.SUCCESS,
                null,
                json(Map.of(
                        "messageId", assistantMessage.getId(),
                        "draftType", draftType.name(),
                        "expiresAt", expiresAt.toString())),
                elapsedMs(saveStartedNanos));

        runService.transition(
                userId,
                runId,
                AgentRunStatus.WAITING_CONFIRMATION);

        taskGuard.finish(
                userId,
                runId,
                executionToken,
                true);

        AgentRunDetailResponse detail = runService.getDetail(userId, runId);

        return new AgentRunExecutionResponse(
                runId,
                detail.conversationId(),
                assistantMessage.getId(),
                detail.status(),
                assistantContent,
                detail);
    }

    @Transactional(timeout = 10)
    public AgentRunExecutionResponse mealDraftPrepared(
            Long userId, String runId, MealRecordDraft draft, String executionToken) {
        return savePreparedDraft(
                userId,
                runId,
                AgentDraftType.MEAL_RECORD,
                Map.of("mealRecord", draft),
                "饮食草稿已生成，请核对后确认保存。",
                "SAVE_MEAL_RECORD_DRAFT",
                executionToken,
                null);
    }

    @Transactional(timeout = 10)
    public AgentRunExecutionResponse mealPlanDraftPrepared(
            Long userId, String runId, MealPlanDraft draft, WorkoutMealLink link, String executionToken) {
        var preview = link == null ? Map.of("mealPlan", draft)
                : Map.of("mealPlan", draft, "workoutMealLink", link);
        return savePreparedDraft(userId, runId, AgentDraftType.MEAL_PLAN, preview,
                "一天三餐已安排，请核对后确认保存。", "SAVE_MEAL_PLAN_DRAFT", executionToken, null);
    }

    @Transactional(timeout = 10)
    public AgentRunExecutionResponse jointDraftPrepared(Long userId, String runId, WorkoutAndMealPlanDraft draft,
            String executionToken, WorkoutTaskState.Update taskUpdate) {
        return savePreparedDraft(userId, runId, AgentDraftType.WORKOUT_AND_MEAL_PLAN, draft,
                "训练计划和一天三餐已生成，请一起核对后确认保存。", "SAVE_WORKOUT_AND_MEAL_DRAFT",
                executionToken, taskUpdate);
    }

    private AgentRunStartResult reuseExisting(
            Long userId,
            String conversationId,
            AgentMessage existing,
            String requestHash) {

        if (existing.getRequestHash() == null) {
            throw new BusinessException(
                    "AGENT_MESSAGE_LEGACY_REPLAY_UNSUPPORTED",
                    "该历史消息缺少请求指纹，请查询原会话结果",
                    HttpStatus.CONFLICT);
        }

        if (!existing.getRequestHash().equals(requestHash)) {
            throw new BusinessException(
                    "AGENT_MESSAGE_ID_REUSED",
                    "相同 clientMessageId 不能用于不同的消息请求",
                    HttpStatus.CONFLICT);
        }

        AgentRun run = runMapper.selectByRequestMessageId(
                existing.getId());

        if (run == null
                || !Objects.equals(run.getUserId(), userId)
                || !Objects.equals(
                        run.getConversationId(),
                        conversationId)
                || !Objects.equals(
                        existing.getRunId(),
                        run.getId())) {

            /*
             * 不在这里补建 Run。
             * 对新数据而言，这种情况说明关联状态异常；
             * 自动补建可能把数据问题转成重复执行。
             */
            throw new BusinessException(
                    "AGENT_MESSAGE_STATE_INVALID",
                    "消息与 Run 的关联状态异常，请查询会话结果",
                    HttpStatus.CONFLICT);
        }

        return AgentRunStartResult.reused(run);
    }

    private String json(Object value) {
        return jsonMapper.writeValueAsString(value);
    }

    private int elapsedMs(long startedNanos) {
        long elapsed = (System.nanoTime() - startedNanos) / 1_000_000L;

        return (int) Math.min(
                Integer.MAX_VALUE,
                Math.max(0L, elapsed));
    }

}
