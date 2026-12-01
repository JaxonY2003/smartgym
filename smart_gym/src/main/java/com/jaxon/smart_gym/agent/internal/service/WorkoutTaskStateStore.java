package com.jaxon.smart_gym.agent.internal.service;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Objects;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.agent.internal.domain.AgentStepStatus;
import com.jaxon.smart_gym.agent.internal.entity.AgentMessage;
import com.jaxon.smart_gym.agent.internal.entity.AgentWorkoutTaskSnapshot;
import com.jaxon.smart_gym.agent.internal.mapper.AgentWorkoutTaskSnapshotMapper;
import com.jaxon.smart_gym.agent.internal.mapper.AgentConversationMapper;
import com.jaxon.smart_gym.agent.internal.dto.SendMessageRequest.WorkoutRevisionRef;
import com.jaxon.smart_gym.agent.internal.model.WorkoutTaskState;
import com.jaxon.smart_gym.agent.internal.model.WorkoutTaskState.Context;
import com.jaxon.smart_gym.agent.internal.model.WorkoutTaskState.Update;
import com.jaxon.smart_gym.common.exception.BusinessException;

import lombok.RequiredArgsConstructor;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class WorkoutTaskStateStore {

    private static final int MAX_STATE_BYTES = 16 * 1024;

    private final AgentWorkoutTaskSnapshotMapper snapshotMapper;
    private final AgentMessageService messageService;
    private final AgentExecutionGuard taskGuard;
    private final AgentRunService runService;
    private final JsonMapper jsonMapper;
    private final AgentConversationMapper conversations;

    /**
     * 轻量只读查询。
     *
     * 这里不会加载健康档案、器械清单或训练记录。
     */
    @Transactional(readOnly = true, timeout = 3)
    public Context load(
            Long userId,
            String conversationId,
            String runId,
            String requestMessageId) {

        int anchor = requireAnchor(
                userId,
                conversationId,
                runId,
                requestMessageId);

        AgentWorkoutTaskSnapshot snapshot =
                snapshotMapper.selectVisible(
                        userId,
                        conversationId,
                        anchor);

        if (snapshot == null) {
            return new Context(
                    userId,
                    conversationId,
                    runId,
                    requestMessageId,
                    anchor,
                    0,
                    null);
        }

        if (snapshot.getStateVersion() == null
                || snapshot.getStateVersion() < 1
                || snapshot.getPublishedSequenceNo() == null
                || snapshot.getPublishedSequenceNo() >= anchor
                || snapshot.getSourceRequestSequenceNo() == null
                || snapshot.getPublishedSequenceNo()
                        <= snapshot.getSourceRequestSequenceNo()) {
            throw invalidState();
        }

        WorkoutTaskState state = decode(snapshot.getStateJson());
        if (state.revisionTask() != null) {
            var conversation = conversations.selectOwnedVisible(userId, conversationId);
            long dismissed = conversation == null || conversation.getWorkoutRevisionDismissedVersion() == null
                    ? 0 : conversation.getWorkoutRevisionDismissedVersion();
            if (snapshot.getStateVersion() <= dismissed) {
                // 保留快照版本用于并发校验，但不能把已退出的目标、追问或 taskId 再交给模型。
                state = new WorkoutTaskState(state.schemaVersion(), java.util.UUID.randomUUID().toString(),
                        WorkoutTaskState.Phase.READY, WorkoutTaskState.emptyPatch(), Map.of(),
                        java.util.List.of(), null);
            }
        }

        return new Context(
                userId,
                conversationId,
                runId,
                requestMessageId,
                anchor,
                snapshot.getStateVersion(),
                state);
    }

    /**
     * 必须加入现有回复/草稿完成事务。
     *
     * 不允许独立开启一个事务提前保存状态。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void publish(
            Long userId,
            String runId,
            String executionToken,
            Update update,
            AgentMessage assistantMessage) {

        Objects.requireNonNull(update, "update");
        Objects.requireNonNull(assistantMessage, "assistantMessage");

        // 锁顺序仍然是 Task -> Run -> Conversation。
        taskGuard.lock(userId, runId, executionToken);

        Context context = update.context();

        if (!Objects.equals(userId, context.userId())
                || !Objects.equals(runId, context.runId())
                || !Objects.equals(
                        assistantMessage.getConversationId(),
                        context.conversationId())
                || !Objects.equals(
                        assistantMessage.getRunId(),
                        runId)
                || !"ASSISTANT".equals(assistantMessage.getRole())
                || assistantMessage.getId() == null
                || assistantMessage.getSequenceNo() == null
                || assistantMessage.getSequenceNo()
                        <= context.requestSequenceNo()) {
            throw invalidState();
        }

        // 会话锁串行化该会话的状态发布，包括“当前还没有快照”的情况。
        messageService.lockConversationForWrite(
                userId,
                context.conversationId());

        int actualAnchor = requireAnchor(
                userId,
                context.conversationId(),
                runId,
                context.requestMessageId());

        if (actualAnchor != context.requestSequenceNo()) {
            throw invalidState();
        }

        /*
         * 这里必须读取最新已提交版本。
         * 不使用本轮开始时读取的旧快照代替这次检查。
         */
        AgentWorkoutTaskSnapshot head =
                snapshotMapper.selectHeadForUpdate(
                        userId,
                        context.conversationId());

        long actualVersion = head == null
                ? 0L
                : head.getStateVersion();

        if (actualVersion != context.expectedVersion()
                || (head != null
                        && head.getSourceRequestSequenceNo()
                                >= actualAnchor)) {
            throw conflict();
        }

        long nextVersion = Math.addExact(actualVersion, 1L);

        String stateJson = jsonMapper.writeValueAsString(update.next());

        if (stateJson.getBytes(StandardCharsets.UTF_8).length
                > MAX_STATE_BYTES) {
            throw invalidState();
        }

        AgentWorkoutTaskSnapshot snapshot =
                new AgentWorkoutTaskSnapshot();

        snapshot.setUserId(userId);
        snapshot.setConversationId(context.conversationId());

        snapshot.setSourceRunId(runId);
        snapshot.setSourceRequestMessageId(
                context.requestMessageId());
        snapshot.setSourceRequestSequenceNo(actualAnchor);

        snapshot.setPublishedMessageId(
                assistantMessage.getId());
        snapshot.setPublishedSequenceNo(
                assistantMessage.getSequenceNo());

        snapshot.setStateVersion(nextVersion);
        snapshot.setStateJson(stateJson);
        snapshot.setCreatedAt(
                LocalDateTime.now(ZoneOffset.UTC));

        if (snapshotMapper.insert(snapshot) != 1) {
            throw invalidState();
        }

        // 审计只记录状态元数据。
        runService.appendStep(
                userId,
                runId,
                "SAVE_WORKOUT_TASK_STATE",
                AgentStepStatus.SUCCESS,
                null,
                jsonMapper.writeValueAsString(
                        Map.of(
                                "taskId", update.next().taskId(),
                                "stateVersion", nextVersion,
                                "phase", update.next().phase().name(),
                                "sourceRequestSequenceNo", actualAnchor,
                                "publishedSequenceNo",
                                assistantMessage.getSequenceNo())),
                0);
    }

    public static WorkoutRevisionRef pendingRevision(
            WorkoutTaskState state) {
        if (state == null || state.phase() != WorkoutTaskState.Phase.COLLECTING || state.revisionTask() == null) {
            return null;
        }
        return new WorkoutRevisionRef(
                state.revisionTask().planId(), state.revisionTask().planVersion());
    }

    private int requireAnchor(
            Long userId,
            String conversationId,
            String runId,
            String requestMessageId) {

        Integer anchor = snapshotMapper.selectRequestAnchor(
                userId,
                conversationId,
                runId,
                requestMessageId);

        if (anchor == null || anchor <= 0) {
            throw new BusinessException(
                    "RESOURCE_NOT_FOUND",
                    "Agent 会话或请求不存在",
                    HttpStatus.NOT_FOUND);
        }

        return anchor;
    }

    private WorkoutTaskState decode(String stateJson) {
        if (stateJson == null
                || stateJson.getBytes(StandardCharsets.UTF_8).length
                        > MAX_STATE_BYTES) {
            throw invalidState();
        }

        try {
            WorkoutTaskState state = jsonMapper.readValue(
                    stateJson,
                    WorkoutTaskState.class);

            if (state == null) {
                throw invalidState();
            }

            return state;
        } catch (RuntimeException error) {
            throw invalidState();
        }
    }

    private BusinessException conflict() {
        return new BusinessException(
                "AGENT_WORKOUT_TASK_CONFLICT",
                "本轮执行期间训练任务已更新，请查看最新结果后重新发送本轮要求",
                HttpStatus.CONFLICT);
    }

    private BusinessException invalidState() {
        return new BusinessException(
                "AGENT_WORKOUT_TASK_STATE_INVALID",
                "训练任务状态异常，请稍后重试",
                HttpStatus.CONFLICT);
    }
}