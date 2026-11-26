package com.jaxon.smart_gym.agent.internal.service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.agent.internal.dto.AgentToolCallResponse;
import com.jaxon.smart_gym.agent.internal.entity.AgentToolCall;
import com.jaxon.smart_gym.agent.internal.mapper.AgentToolCallMapper;
import com.jaxon.smart_gym.agent.internal.model.AgentToolExecutionContext;
import com.jaxon.smart_gym.agent.internal.tool.AgentToolCatalog;

import lombok.RequiredArgsConstructor;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class AgentToolCallService {

    private static final Logger log = LoggerFactory.getLogger(AgentToolCallService.class);

    private final AgentToolCallMapper mapper;

    private final AgentExecutionGuard executionGuard;

    private final JsonMapper jsonMapper;

    /**
     * 查询前的短事务：
     * 检查执行资格，插入一条 RUNNING 记录。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 3)
    public AgentToolCallResponse start(
            AgentToolExecutionContext context,
            String toolName,
            Map<String, Object> requestSummary) {

        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(toolName, "toolName");
        Objects.requireNonNull(requestSummary, "requestSummary");

        executionGuard.lock(
                context.userId(),
                context.runId(),
                context.executionToken());

        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

        AgentToolCall call = new AgentToolCall();
        call.setRunId(context.runId());
        call.setToolCallId(
                "tool_" + UUID.randomUUID().toString().replace("-", ""));
        call.setToolName(toolName);
        call.setRequestJson(
                jsonMapper.writeValueAsString(requestSummary));
        call.setStatus("RUNNING");
        call.setCreatedAt(now);
        call.setUpdatedAt(now);

        if (mapper.insert(call) != 1) {
            throw new IllegalStateException(
                    "工具调用开始记录写入失败");
        }

        return toResponse(call);
    }

    /**
     * 查询成功后的短事务：
     * 再次检查租约，并记录安全结果摘要。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 3)
    public AgentToolCallResponse succeed(
            AgentToolExecutionContext context,
            AgentToolCallResponse started,
            Map<String, Object> responseSummary,
            int durationMs) {

        Objects.requireNonNull(responseSummary, "responseSummary");

        Object value = responseSummary.get("summary");

        if (!(value instanceof String summary)
                || summary.isBlank()) {
            throw new IllegalArgumentException(
                    "工具成功结果缺少安全摘要");
        }

        return finish(
                context,
                started,
                "SUCCESS",
                responseSummary,
                null,
                durationMs,
                summary);
    }

    /**
     * 普通查询失败后的短事务。
     *
     * 这里只保存固定安全文案，不保存原始异常内容。
     * 原始异常继续由现有网关负责转换。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 3)
    public AgentToolCallResponse fail(
            AgentToolExecutionContext context,
            AgentToolCallResponse started,
            int durationMs) {

        Objects.requireNonNull(started, "started");

        String summary = AgentToolCatalog.failureSummary(
                started.tool());

        return finish(
                context,
                started,
                "FAILED",
                Map.of("summary", summary),
                summary,
                durationMs,
                summary);
    }

    @Transactional(readOnly = true)
    public List<AgentToolCallResponse> listOwned(
            Long userId,
            String runId) {

        return mapper.selectOwnedForRun(userId, runId)
                .stream()
                .map(this::toResponse)
                .toList();
    }

    private AgentToolCallResponse finish(
            AgentToolExecutionContext context,
            AgentToolCallResponse started,
            String status,
            Map<String, Object> responseSummary,
            String errorMessage,
            int durationMs,
            String summary) {

        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(started, "started");

        if (!Objects.equals(
                context.runId(),
                started.runId())) {
            throw new IllegalStateException(
                    "工具调用与当前 Run 不一致");
        }

        executionGuard.lock(
                context.userId(),
                context.runId(),
                context.executionToken());

        int safeDurationMs = Math.max(0, durationMs);

        int changed = mapper.finishRunning(
                context.runId(),
                started.toolCallId(),
                started.tool(),
                status,
                jsonMapper.writeValueAsString(responseSummary),
                errorMessage,
                safeDurationMs);

        if (changed != 1) {
            throw new IllegalStateException(
                    "工具调用已结束或记录不存在");
        }

        return new AgentToolCallResponse(
                context.runId(),
                started.toolCallId(),
                started.tool(),
                "SUCCESS".equals(status) ? "success" : "failed",
                (long) safeDurationMs,
                summary);
    }

    private AgentToolCallResponse toResponse(
            AgentToolCall call) {

        String clientStatus = switch (call.getStatus()) {
            case "RUNNING" -> "running";
            case "SUCCESS" -> "success";
            case "FAILED" -> "failed";
            default -> throw new IllegalStateException(
                    "未知工具调用状态");
        };

        String summary = switch (call.getStatus()) {
            case "RUNNING" ->
                AgentToolCatalog.runningSummary(
                        call.getToolName());

            case "SUCCESS" ->
                readSuccessSummary(call);

            case "FAILED" ->
                call.getErrorMessage() == null
                        || call.getErrorMessage().isBlank()
                                ? AgentToolCatalog.failureSummary(
                                        call.getToolName())
                                : call.getErrorMessage();

            default -> throw new IllegalStateException(
                    "未知工具调用状态");
        };

        return new AgentToolCallResponse(
                call.getRunId(),
                call.getToolCallId(),
                call.getToolName(),
                clientStatus,
                call.getDurationMs() == null
                        ? null
                        : call.getDurationMs().longValue(),
                summary);
    }

    private String readSuccessSummary(
            AgentToolCall call) {

        String json = call.getResponseJson();

        if (json == null || json.isBlank()) {
            return "查询完成";
        }

        try {
            Map<String, Object> value = jsonMapper.readValue(
                    json,
                    new TypeReference<Map<String, Object>>() {
                    });

            Object summary = value.get("summary");

            if (summary instanceof String text
                    && !text.isBlank()) {
                return text;
            }
        } catch (JacksonException error) {
            // 不把损坏的 JSON 或原始内容输出给前端。
            log.warn(
                    "Unable to read tool summary, runId={}, toolCallId={}",
                    call.getRunId(),
                    call.getToolCallId());
        }

        return "查询完成";
    }
}
