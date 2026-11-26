package com.jaxon.smart_gym.agent.internal.tool;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.jaxon.smart_gym.agent.internal.dto.AgentToolCallResponse;
import com.jaxon.smart_gym.agent.internal.model.AgentToolExecutionContext;
import com.jaxon.smart_gym.agent.internal.service.AgentToolCallService;
import java.util.Map;

/** 测试用存储边界；真实事务、幂等与归属由 MySQL 集成用例验证。 */
final class ToolTraceTestSupport {
    private ToolTraceTestSupport() { }
    static void stubLifecycle(AgentToolCallService calls) {
        when(calls.start(any(), anyString(), anyMap())).thenAnswer(i -> {
            AgentToolExecutionContext c = i.getArgument(0);
            return new AgentToolCallResponse(c.runId(), "tool-" + java.util.UUID.randomUUID(), i.getArgument(1),
                    "running", null, AgentToolCatalog.runningSummary(i.getArgument(1)));
        });
        when(calls.succeed(any(), any(), anyMap(), anyInt())).thenAnswer(i -> {
            AgentToolCallResponse started = i.getArgument(1);
            Map<String, Object> summary = i.getArgument(2);
            return new AgentToolCallResponse(started.runId(), started.toolCallId(), started.tool(),
                    "success", ((Integer) i.getArgument(3)).longValue(), (String) summary.get("summary"));
        });
        when(calls.fail(any(), any(), anyInt())).thenAnswer(i -> {
            AgentToolCallResponse started = i.getArgument(1);
            return new AgentToolCallResponse(started.runId(), started.toolCallId(), started.tool(),
                    "failed", ((Integer) i.getArgument(2)).longValue(), AgentToolCatalog.failureSummary(started.tool()));
        });
    }
}
