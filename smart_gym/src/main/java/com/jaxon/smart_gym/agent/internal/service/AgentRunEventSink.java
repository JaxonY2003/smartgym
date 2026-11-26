package com.jaxon.smart_gym.agent.internal.service;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import org.slf4j.LoggerFactory;

import com.jaxon.smart_gym.agent.internal.domain.AgentDraftType;
import com.jaxon.smart_gym.agent.internal.domain.AgentRunStatus;
import com.jaxon.smart_gym.agent.internal.dto.AgentToolCallResponse;
import com.jaxon.smart_gym.agent.internal.dto.KnowledgeSourceRef;

@FunctionalInterface
public interface AgentRunEventSink {

    AgentRunEventSink NOOP = (eventName, date) -> {
    };

    void send(String eventName, Object data);

    record Status(
            String runId,
            String node,
            String message) {
    }

    record Source(String runId, List<KnowledgeSourceRef> sources) {}

    record Token(
            String runId,
            String content) {
    }

    record Usage(
            int inputTokens,
            int outputTokens) {
    }

    record Done(
            String runId,
            String messageId,
            AgentRunStatus status,
            Usage usage) {
    }

    record Failure(
            String runId,
            String code,
            String message) {
    }

    record PlanPreview(
            String runId,
            AgentDraftType draftType,
            boolean requiresConfirmation,
            Map<String, Object> draft,
            OffsetDateTime expiresAt) {
    }

    record RunReused(
            String runId,
            AgentRunStatus status) {
    }

    /**
     * 工具进度发送失败，不能改变业务执行结果。
     *
     * 只能在工具记录事务已经提交之后调用。
     */
    default void toolCall(AgentToolCallResponse call) {
        try {
            send("tool_call", call);
        } catch (RuntimeException error) {
            LoggerFactory.getLogger(AgentRunEventSink.class)
                    .warn(
                            "Tool progress delivery failed, runId={}, toolCallId={}",
                            call.runId(),
                            call.toolCallId());
        }
    }

}
