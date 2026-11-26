package com.jaxon.smart_gym.agent.internal.tool;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static com.jaxon.smart_gym.agent.internal.support.FitnessProfileTestFixtures.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink;
import tools.jackson.databind.json.JsonMapper;

class FitnessProfileToolsTests {
    private final FitnessProfileToolExecutor executor = mock(FitnessProfileToolExecutor.class);
    private final ToolCallback callback = ToolCallbacks.from(new FitnessProfileTools(executor))[0];
    private final JsonMapper json = JsonMapper.builder().build();
    @Test void schemaHasNoModelControlledIdentityDateOrBusinessArguments() {
        var definition = callback.getToolDefinition(); var schema = json.readTree(definition.inputSchema());
        assertEquals("getMyFitnessProfile", definition.name()); assertEquals(0, schema.path("properties").size());
        assertEquals(0, schema.path("required").size()); assertFalse(callback.getToolMetadata().returnDirect());
        for (String field : List.of("userId", "runId", "executionToken", "referenceDate", "toolContext"))
            assertFalse(definition.inputSchema().contains(field), field);
    }
    @ParameterizedTest @ValueSource(strings = {"{}", "{\"userId\":999,\"referenceDate\":\"2099-01-01\",\"executionToken\":\"spoof\"}"})
    void emptyOrForgedArgumentsAlwaysUseTrustedContext(String args) {
        var context = context(1001, "profile-callback"); var events = mock(AgentRunEventSink.class);
        when(executor.query(same(context), same(events))).thenReturn(snapshot(true));
        var data = json.readTree(callback.call(args, new ToolContext(AgentToolContextSupport.toMap(context, events))));
        verify(executor).query(same(context), same(events));
        assertEquals("68.25", data.path("weightKg").asString()); assertEquals("BODY_METRIC", data.path("weightSource").asString());
        for (String field : List.of("userId", "runId", "executionToken", "birthDate", "medicalNotice", "note"))
            assertFalse(data.has(field), field);
    }
    @ParameterizedTest @ValueSource(ints = {0, 1, 2, 3})
    void rejectsMissingOrWrongTrustedContextBeforeExecutor(int kind) {
        ToolContext context = switch (kind) {
            case 0 -> null;
            case 1 -> new ToolContext(Map.of());
            case 2 -> new ToolContext(Map.of(AgentToolContextSupport.EXECUTION_CONTEXT_KEY, "forged"));
            default -> new ToolContext(Map.of("userId", 1001L));
        };
        assertThrows(RuntimeException.class, () -> callback.call("{}", context));
        verifyNoInteractions(executor);
    }
    @Test void missingSinkUsesNoopForExistingLocalCallers() {
        var context = context(1001, "profile-noop"); when(executor.query(any(), any())).thenReturn(snapshot(false));
        callback.call("{}", new ToolContext(Map.of(AgentToolContextSupport.EXECUTION_CONTEXT_KEY, context)));
        verify(executor).query(same(context), same(AgentRunEventSink.NOOP));
    }
    @Test void wrongSinkIsRejectedBeforeExecutor() {
        var context = context(1001, "profile-bad-sink");
        assertThrows(RuntimeException.class, () -> callback.call("{}", new ToolContext(Map.of(
                AgentToolContextSupport.EXECUTION_CONTEXT_KEY, context, AgentToolContextSupport.EVENT_SINK_KEY, "forged"))));
        verifyNoInteractions(executor);
    }
}
