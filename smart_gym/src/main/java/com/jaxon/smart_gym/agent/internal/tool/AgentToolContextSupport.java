package com.jaxon.smart_gym.agent.internal.tool;

import java.util.Map;
import java.util.Objects;

import org.springframework.ai.chat.model.ToolContext;

import com.jaxon.smart_gym.agent.internal.model.AgentToolExecutionContext;
import com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink;

public final class AgentToolContextSupport {

    static final String EXECUTION_CONTEXT_KEY =
            "smartGym.agent.execution";

    static final String EVENT_SINK_KEY =
            "smartGym.agent.events";

    private AgentToolContextSupport() {
    }

    /**
     * 保留原有无事件调用方式。
     */
    public static Map<String, Object> toMap(
            AgentToolExecutionContext executionContext) {

        return toMap(
                executionContext,
                AgentRunEventSink.NOOP);
    }

    public static Map<String, Object> toMap(
            AgentToolExecutionContext executionContext,
            AgentRunEventSink events) {

        if (executionContext == null) {
            throw missingContext();
        }

        return Map.of(
                EXECUTION_CONTEXT_KEY,
                executionContext,
                EVENT_SINK_KEY,
                Objects.requireNonNull(events, "events"));
    }

    public static AgentToolExecutionContext requireExecution(
            ToolContext toolContext) {

        if (toolContext == null) {
            throw missingContext();
        }

        Object value = toolContext.getContext()
                .get(EXECUTION_CONTEXT_KEY);

        if (!(value instanceof AgentToolExecutionContext context)) {
            throw missingContext();
        }

        return context;
    }

    public static AgentRunEventSink events(
            ToolContext toolContext) {

        if (toolContext == null) {
            throw missingContext();
        }

        Object value = toolContext.getContext()
                .get(EVENT_SINK_KEY);

        // 兼容原有未携带回调的本地调用。
        if (value == null) {
            return AgentRunEventSink.NOOP;
        }

        if (!(value instanceof AgentRunEventSink events)) {
            throw new IllegalStateException(
                    "无效的 Agent 工具事件回调");
        }

        return events;
    }

    private static IllegalStateException missingContext() {
        return new IllegalStateException(
                "缺少有效的 Agent 工具执行上下文");
    }
}