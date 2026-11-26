package com.jaxon.smart_gym.agent.internal.service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import com.jaxon.smart_gym.agent.internal.domain.AgentConfirmationStatus;
import com.jaxon.smart_gym.agent.internal.domain.AgentDraftType;
import com.jaxon.smart_gym.agent.internal.domain.AgentIntent;
import com.jaxon.smart_gym.agent.internal.domain.AgentRunStateMachine;
import com.jaxon.smart_gym.agent.internal.domain.AgentRunStatus;
import com.jaxon.smart_gym.agent.internal.domain.AgentStepStatus;
import com.jaxon.smart_gym.agent.internal.dto.KnowledgeSourceRef;
import com.jaxon.smart_gym.agent.internal.dto.AgentRunDetailResponse;
import com.jaxon.smart_gym.agent.internal.dto.AgentStepResponse;
import com.jaxon.smart_gym.agent.internal.entity.AgentRun;
import com.jaxon.smart_gym.agent.internal.entity.AgentStep;
import com.jaxon.smart_gym.agent.internal.mapper.AgentConversationMapper;
import com.jaxon.smart_gym.agent.internal.mapper.AgentRunMapper;
import com.jaxon.smart_gym.agent.internal.mapper.AgentStepMapper;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.openai.models.beta.agents.AgentSession.Agent;

import tools.jackson.databind.ObjectMapper;

@Service
public class AgentRunService {

    private final AgentRunMapper runMapper;
    private final AgentStepMapper stepMapper;
    private final AgentConversationMapper conversationMapper;
    private final JsonMapper jsonMapper;
    private final AgentToolCallService toolCallService;

    public AgentRunService(
            AgentRunMapper runMapper,
            AgentStepMapper stepMapper,
            AgentConversationMapper conversationMapper,
            JsonMapper jsonMapper,
            AgentToolCallService toolCallService) {

        this.runMapper = runMapper;
        this.stepMapper = stepMapper;
        this.conversationMapper = conversationMapper;
        this.jsonMapper = jsonMapper;
        this.toolCallService = toolCallService;
    }

    /**
     * 创建一条 RUNNING 状态的 Agent Run。
     */
    @Transactional
    public AgentRun createRun(
            Long userId,
            String conversationId,
            String requestMessageId) {

        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

        AgentRun run = new AgentRun();
        run.setId(newRunId());
        run.setUserId(userId);
        run.setConversationId(conversationId);
        run.setRequestMessageId(requestMessageId);
        run.setStatus(AgentRunStatus.RUNNING.name());
        run.setConfirmationStatus(AgentConfirmationStatus.NOT_REQUIRED.name());
        run.setCreatedAt(now);
        run.setUpdatedAt(now);

        runMapper.insert(run);

        return run;
    }

    /**
     * 给某个 Run 追加一步。
     */
    @Transactional
    public AgentStep appendStep(
            Long userId,
            String runId,
            String node,
            AgentStepStatus status,
            String inputJson,
            String outputJson,
            Integer durationMs) {

        AgentRun run = findOwnedRun(userId, runId);

        if (!AgentRunStatus.RUNNING.name().equals(run.getStatus())) {
            throw new BusinessException(
                    "AGENT_RUN_INVALID_STATE",
                    "当前 Run 已经结束，不能继续追加步骤",
                    HttpStatus.CONFLICT);
        }

        Integer maxStepNo = stepMapper.selectMaxStepNo(runId);

        if (maxStepNo == null) {
            maxStepNo = 0;
        }

        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

        AgentStep step = new AgentStep();
        step.setRunId(runId);
        step.setStepNo(maxStepNo + 1);
        step.setNode(node);
        step.setStatus(status.name());
        step.setInputJson(inputJson);
        step.setOutputJson(outputJson);
        step.setDurationMs(durationMs);
        step.setStartedAt(now);
        step.setEndedAt(now);
        step.setCreatedAt(now);
        step.setUpdatedAt(now);

        if (status == AgentStepStatus.RUNNING) {
            step.setEndedAt(null);
        } else {
            step.setEndedAt(now);
        }

        stepMapper.insert(step);

        return step;
    }

    /**
     * 更新 Run 状态。
     *
     * 例如：
     * RUNNING -> COMPLETED
     * RUNNING -> FAILED
     * RUNNING -> WAITING_CONFIRMATION
     */
    @Transactional
    public void transition(
            Long userId,
            String runId,
            AgentRunStatus targetStatus) {

        transition(userId, runId, targetStatus, List.of());
    }

    @Transactional
    public void transition(
            Long userId,
            String runId,
            AgentRunStatus targetStatus,
            List<KnowledgeSourceRef> sources) {

        AgentRun run = findOwnedRun(userId, runId);
        AgentRunStatus currentStatus = parseRunStatus(run.getStatus());

        // 校验本次真正要执行的状态转换。
        AgentRunStateMachine.assertTransition(
                currentStatus,
                targetStatus);

        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

        Integer totalDurationMs = calculateDurationMs(run.getCreatedAt(), now);

        LambdaUpdateWrapper<AgentRun> update = new LambdaUpdateWrapper<>();
        update.eq(AgentRun::getId, runId)
                .eq(AgentRun::getUserId, userId)
                // 更新时再次检查旧状态，防止覆盖其他请求的更新。
                .eq(AgentRun::getStatus, currentStatus.name())
                .set(AgentRun::getStatus, targetStatus.name())
                .set(AgentRun::getUpdatedAt, now)
                .set(AgentRun::getTotalDurationMs, totalDurationMs);

        if (isCompletedStatus(targetStatus)) {
            update.set(AgentRun::getCompletedAt, now);
        }

        if (!sources.isEmpty()) {
            update.set(AgentRun::getKnowledgeSourcesJson, jsonMapper.writeValueAsString(sources));
        }

        int affectedRows = runMapper.update(null, update);

        if (affectedRows != 1) {
            throw new BusinessException(
                    "AGENT_RUN_CONCURRENT_UPDATE",
                    "Agent Run 已被其他请求更新，请重新查询",
                    HttpStatus.CONFLICT);
        }
    }

    /**
     * 将 Run 标记为失败。
     */
    @Transactional
    public void markFailed(
            Long userId,
            String runId,
            String errorCode,
            String errorMessage) {
        AgentRun run = findOwnedRun(userId, runId);

        AgentRunStatus currentStatus = parseRunStatus(run.getStatus());

        AgentRunStateMachine.assertTransition(currentStatus,
                AgentRunStatus.FAILED);

        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

        Integer totalDurationMs = calculateDurationMs(
                run.getCreatedAt(),
                now);

        String storedErrorCode = errorCode == null || errorCode.isBlank()
                ? "AGENT_EXECUTION_FAILED"
                : errorCode;

        String storedErrorMessage = errorMessage == null || errorMessage.isBlank()
                ? "Agent 执行失败"
                : errorMessage;

        // 对齐现有数据库字段长度。
        if (storedErrorCode.length() > 64) {
            storedErrorCode = storedErrorCode.substring(0, 64);
        }

        if (storedErrorMessage.length() > 1000) {
            storedErrorMessage = storedErrorMessage.substring(0, 1000);
        }

        LambdaUpdateWrapper<AgentRun> update = new LambdaUpdateWrapper<>();

        update
                .eq(AgentRun::getId, runId)
                .eq(AgentRun::getUserId, userId)
                .eq(AgentRun::getStatus, currentStatus.name())
                .set(AgentRun::getStatus, AgentRunStatus.FAILED.name())
                .set(AgentRun::getErrorCode, storedErrorCode)
                .set(AgentRun::getErrorMessage, storedErrorMessage)
                .set(AgentRun::getCompletedAt, now)
                .set(AgentRun::getTotalDurationMs, totalDurationMs)
                .set(AgentRun::getUpdatedAt, now);

        int affectedRows = runMapper.update(update);

        if (affectedRows != 1) {
            throw new BusinessException(
                    "AGENT_RUN_CONCURRENT_UPDATE",
                    "Agent Run 已被其他请求更新，请重新查询",
                    HttpStatus.CONFLICT);
        }
    }

    @Transactional
    public void updateIntent(
            Long userId,
            String runId,
            AgentIntent intent) {

        AgentRun run = findOwnedRun(userId, runId);

        if (!AgentRunStatus.RUNNING.name().equals(run.getStatus())) {
            throw new BusinessException(
                    "AGENT_RUN_INVALID_STATE",
                    "只有执行中的 Run 可以保存分类结果",
                    HttpStatus.CONFLICT);
        }

        LambdaUpdateWrapper<AgentRun> update = new LambdaUpdateWrapper<>();

        update.eq(AgentRun::getId, runId)
                .eq(AgentRun::getUserId, userId)
                .eq(AgentRun::getStatus, AgentRunStatus.RUNNING.name())
                .set(AgentRun::getIntent, intent == null ? null : intent.name())
                .set(AgentRun::getUpdatedAt, LocalDateTime.now(ZoneOffset.UTC));

        int affectedRows = runMapper.update(update);

        if (affectedRows != 1) {
            throw new BusinessException(
                    "AGENT_RUN_CONCURRENT_UPDATE",
                    "Agent Run 已被其他请求更新，请重新查询",
                    HttpStatus.CONFLICT);
        }
    }

    /*
     * 保存结构化草稿。
     */
    @Transactional
    public void saveDraft(
            Long userId,
            String runId,
            AgentDraftType draftType,
            String draftJson,
            AgentConfirmationStatus confirmationStatus,
            OffsetDateTime expiresAt) {

        if (draftType == null) {
            throw new IllegalArgumentException(
                    "draftType 不能为空");
        }

        if (draftJson == null || draftJson.isBlank()) {
            throw new IllegalArgumentException(
                    "draftJson 不能为空");
        }

        if (confirmationStatus != AgentConfirmationStatus.PENDING) {
            throw new IllegalArgumentException(
                    "新生成草稿的确认状态必须为 PENDING");
        }

        if (expiresAt == null
                || !expiresAt.isAfter(OffsetDateTime.now(ZoneOffset.UTC))) {

            throw new IllegalArgumentException(
                    "草稿过期时间必须晚于当前时间");
        }

        AgentRun run = findOwnedRun(userId, runId);

        AgentRunStatus currentStatus = parseRunStatus(run.getStatus());

        if (currentStatus != AgentRunStatus.RUNNING) {
            throw new BusinessException("AGENT_RUN_INVALID_STATE",
                    "只有 RUNNING 状态的 Run 可以保存草稿",
                    HttpStatus.CONFLICT);
        }

        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

        LocalDateTime expiresAtUtc = expiresAt
                .withOffsetSameInstant(ZoneOffset.UTC)
                .toLocalDateTime();

        LambdaUpdateWrapper<AgentRun> update = new LambdaUpdateWrapper<>();

        update
                .eq(AgentRun::getId, runId)
                .eq(AgentRun::getUserId, userId)
                .eq(
                        AgentRun::getStatus,
                        AgentRunStatus.RUNNING.name())
                .set(
                        AgentRun::getDraftType,
                        draftType.name())
                .set(
                        AgentRun::getDraftJson,
                        draftJson)
                .set(AgentRun::getDraftExpiresAt,
                        expiresAt)
                .set(
                        AgentRun::getConfirmationStatus,
                        confirmationStatus.name())
                .set(
                        AgentRun::getUpdatedAt,
                        now);

        int affectedRows = runMapper.update(null, update);

        if (affectedRows != 1) {
            throw new BusinessException(
                    "AGENT_RUN_CONCURRENT_UPDATE",
                    "Agent Run 已被其他请求更新，请重新查询",
                    HttpStatus.CONFLICT);
        }
    }

    /**
     * 查询当前用户自己的 Run 详情。
     */
    @Transactional(readOnly = true)
    public AgentRunDetailResponse getDetail(
            Long userId,
            String runId) {

        AgentRun run = findOwnedRun(userId, runId);
        if (conversationMapper.selectOwnedVisible(userId, run.getConversationId()) == null) {
            throw new BusinessException("RESOURCE_NOT_FOUND", "Agent Run 不存在", HttpStatus.NOT_FOUND);
        }

        List<AgentStep> steps = stepMapper.selectList(
                new LambdaQueryWrapper<AgentStep>()
                        .eq(AgentStep::getRunId, runId)
                        .orderByAsc(AgentStep::getStepNo)
                        .orderByAsc(AgentStep::getId));

        List<AgentStepResponse> stepResponses = steps.stream()
                .map(this::toStepResponse)
                .toList();

        return new AgentRunDetailResponse(
                run.getId(),
                run.getConversationId(),
                parseRunStatus(run.getStatus()),
                parseIntent(run.getIntent()),
                stepResponses,
                parseDraftType(run.getDraftType()),
                parseDraft(run.getDraftJson()),
                toUtc(run.getCreatedAt()),
                toUtc(run.getCompletedAt()),
                run.getErrorCode(),
                run.getErrorMessage(),
                parseConfirmationStatus(run.getConfirmationStatus()),
                toUtc(run.getDraftExpiresAt()),
                toolCallService.listOwned(userId, runId),
                parseKnowledgeSources(run.getKnowledgeSourcesJson()));
    }

    /**
     * 查询属于当前用户的 Run。
     */
    private AgentRun findOwnedRun(
            Long userId,
            String runId) {

        AgentRun run = runMapper.selectOne(
                new LambdaQueryWrapper<AgentRun>()
                        .eq(
                                AgentRun::getId,
                                runId)
                        .eq(
                                AgentRun::getUserId,
                                userId));

        if (run == null) {
            throw new BusinessException(
                    "RESOURCE_NOT_FOUND",
                    "Agent Run 不存在",
                    HttpStatus.NOT_FOUND);
        }

        return run;
    }

    private AgentRunStatus parseRunStatus(String value) {
        if (value == null) {
            throw new BusinessException(
                    "AGENT_RUN_INVALID_STATE",
                    "Agent Run 状态为空",
                    HttpStatus.INTERNAL_SERVER_ERROR);
        }

        try {
            return AgentRunStatus.valueOf(value);
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(
                    "AGENT_RUN_INVALID_STATE",
                    "Agent Run 状态无法识别：" + value,
                    HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private AgentIntent parseIntent(String value) {
        if (value == null) {
            return null;
        }

        try {
            return AgentIntent.valueOf(value);
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private AgentDraftType parseDraftType(String value) {
        if (value == null) {
            return null;
        }

        try {
            return AgentDraftType.valueOf(value);
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private List<KnowledgeSourceRef> parseKnowledgeSources(String value) {
        if (value == null) {
            return List.of();
        }
        return jsonMapper.readValue(value, new TypeReference<List<KnowledgeSourceRef>>() {});
    }

    private Map<String, Object> parseDraft(String draftJson) {
        if (draftJson == null || draftJson.isBlank()) {
            return null;
        }

        try {
            return jsonMapper.readValue(
                    draftJson,
                    new TypeReference<Map<String, Object>>() {
                    });
        } catch (JacksonException exception) {
            throw new BusinessException(
                    "AGENT_DRAFT_PARSE_FAILED",
                    "Agent 草稿数据格式错误",
                    HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private AgentConfirmationStatus parseConfirmationStatus(
            String value) {

        if (value != null) {
            try {
                return AgentConfirmationStatus.valueOf(value);
            } catch (IllegalArgumentException ignored) {
                // 统一在下面转换为业务异常。
            }
        }
        throw new BusinessException(
                "AGENT_RUN_INVALID_STATE",
                "Agent 草稿确认状态无法识别",
                HttpStatus.INTERNAL_SERVER_ERROR);
    }

    private Integer calculateDurationMs(
            LocalDateTime start,
            LocalDateTime end) {

        if (start == null || end == null) {
            return null;
        }

        long duration = Duration.between(start, end).toMillis();

        if (duration > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }

        return (int) Math.max(duration, 0);
    }

    private boolean isCompletedStatus(
            AgentRunStatus status) {

        return status == AgentRunStatus.COMPLETED
                || status == AgentRunStatus.CONFIRMED
                || status == AgentRunStatus.REJECTED
                || status == AgentRunStatus.FAILED;
    }

    private AgentStepResponse toStepResponse(AgentStep step) {
        return new AgentStepResponse(step.getNode(), step.getStatus(),
                toUtc(step.getStartedAt()), step.getDurationMs() == null
                        ? null
                        : step.getDurationMs().longValue());
    }

    private OffsetDateTime toUtc(LocalDateTime value) {
        return value == null
                ? null
                : value.atOffset(ZoneOffset.UTC);
    }

    private String newRunId() {
        return "run_"
                + UUID.randomUUID()
                        .toString()
                        .replace("-", "");
    }
}
