package com.jaxon.smart_gym.agent.internal.tool;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static com.jaxon.smart_gym.agent.internal.support.FitnessProfileTestFixtures.*;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import com.jaxon.smart_gym.agent.internal.context.FitnessProfileQueryService;
import com.jaxon.smart_gym.agent.internal.dto.AgentToolCallResponse;
import com.jaxon.smart_gym.agent.internal.service.*;

class FitnessProfileToolExecutorTests {
    private final AgentToolCallService calls = mock(AgentToolCallService.class);
    private final FitnessProfileQueryService queries = mock(FitnessProfileQueryService.class);
    private final FitnessProfileToolExecutor executor = new FitnessProfileToolExecutor(calls, queries);
    private final List<AgentToolCallResponse> events = new ArrayList<>();
    private final AgentRunEventSink sink = (name, value) -> {
        assertEquals("tool_call", name); events.add((AgentToolCallResponse) value);
    };
    @BeforeEach void setup() { ToolTraceTestSupport.stubLifecycle(calls); }
    @ParameterizedTest @ValueSource(booleans = {true, false})
    @SuppressWarnings({"rawtypes", "unchecked"})
    void commitsLifecycleAndOnlySafeAuditMetadataBeforeReturningData(boolean available) {
        var context = context(1001, "profile-lifecycle"); var result = snapshot(available);
        when(queries.query(1001L, REFERENCE)).thenReturn(result);
        assertSame(result, executor.query(context, sink));
        var requests = ArgumentCaptor.forClass(Map.class); var responses = ArgumentCaptor.forClass(Map.class);
        var order = inOrder(calls, queries);
        order.verify(calls).start(eq(context), eq(FitnessProfileTools.TOOL_NAME), requests.capture());
        order.verify(queries).query(1001L, REFERENCE);
        order.verify(calls).succeed(eq(context), any(), responses.capture(), anyInt()); order.verifyNoMoreInteractions();
        assertEquals(Map.of("referenceDateUtc", REFERENCE.toString(), "queryTimezone", "UTC"), requests.getValue());
        assertEquals(Set.of("profileAvailable", "summary"), responses.getValue().keySet());
        assertEquals(available, responses.getValue().get("profileAvailable"));
        assertEquals(available ? "已读取健康档案与训练目标" : "已读取可用个人资料，基础档案尚未建立", responses.getValue().get("summary"));
        assertEquals(List.of("running", "success"), events.stream().map(AgentToolCallResponse::status).toList());
        assertEquals("正在读取健康档案与训练目标", events.getFirst().summary());
        assertEquals(events.getFirst().toolCallId(), events.getLast().toolCallId());
        assertTrue(events.getLast().durationMs() >= 0);
        String audit = requests.getValue().toString() + responses.getValue();
        for (String secret : List.of(context.executionToken(), "68.25", "private-constraint-marker", "synthetic-dumbbell"))
            assertFalse(audit.contains(secret), secret);
    }
    @Test void noopEntryPointKeepsSameLifecycle() {
        when(queries.query(anyLong(), any())).thenReturn(snapshot(true));
        assertNotNull(executor.query(context(1001, "noop")));
        verify(calls).succeed(any(), any(), anyMap(), anyInt());
    }
    @ParameterizedTest @ValueSource(strings = {"query", "null-result"})
    void ordinaryFailureIsRecordedWithoutReturningResult(String mode) {
        var error = new IllegalStateException("private-database-detail");
        if (mode.equals("query")) when(queries.query(anyLong(), any())).thenThrow(error);
        var thrown = assertThrows(RuntimeException.class, () -> executor.query(context(1001, "failed"), sink));
        if (mode.equals("query")) assertSame(error, thrown);
        verify(calls).fail(any(), any(), anyInt()); verify(calls, never()).succeed(any(), any(), anyMap(), anyInt());
        assertEquals(List.of("running", "failed"), events.stream().map(AgentToolCallResponse::status).toList());
        assertEquals("读取健康档案失败，请稍后重试", events.getLast().summary());
        assertFalse(events.toString().contains("private-database-detail"));
    }
    @ParameterizedTest @ValueSource(strings = {"start", "query", "success", "failure-record"})
    void leaseLossAtEveryBoundaryPropagatesAndNeverReturnsProfile(String stage) {
        var lost = new AgentExecutionLostException("lost-profile-run");
        when(queries.query(anyLong(), any())).thenReturn(snapshot(true));
        switch (stage) {
            case "start" -> doThrow(lost).when(calls).start(any(), anyString(), anyMap());
            case "query" -> when(queries.query(anyLong(), any())).thenThrow(lost);
            case "success" -> doThrow(lost).when(calls).succeed(any(), any(), anyMap(), anyInt());
            case "failure-record" -> {
                when(queries.query(anyLong(), any())).thenThrow(new IllegalStateException("query-failure"));
                doThrow(lost).when(calls).fail(any(), any(), anyInt());
            }
        }
        assertSame(lost, assertThrows(AgentExecutionLostException.class, () -> executor.query(context(1001, "lost"), sink)));
        if (stage.equals("start")) { verifyNoInteractions(queries); assertTrue(events.isEmpty()); }
        if (!stage.equals("failure-record")) verify(calls, never()).fail(any(), any(), anyInt());
        assertTrue(events.stream().noneMatch(e -> e.status().equals("success") || e.status().equals("failed")));
    }
    @ParameterizedTest @ValueSource(booleans = {true, false})
    void auditFailurePreservesOriginalQueryErrorAndAvoidsSelfSuppression(boolean sameError) {
        var original = new IllegalStateException("query-failure"); var audit = sameError ? original : new IllegalStateException("audit-failure");
        when(queries.query(anyLong(), any())).thenThrow(original); doThrow(audit).when(calls).fail(any(), any(), anyInt());
        assertSame(original, assertThrows(IllegalStateException.class, () -> executor.query(context(1001, "audit-failed"), sink)));
        assertEquals(sameError ? 0 : 1, original.getSuppressed().length);
        if (!sameError) assertSame(audit, original.getSuppressed()[0]);
    }
    @Test void disconnectedEventSinkDoesNotUndoCommittedSuccess() {
        when(queries.query(anyLong(), any())).thenReturn(snapshot(true));
        assertNotNull(executor.query(context(1001, "disconnected"), (name, data) -> { throw new IllegalStateException("closed"); }));
        verify(calls).succeed(any(), any(), anyMap(), anyInt());
    }
    @ParameterizedTest @ValueSource(booleans = {true, false})
    void missingContextOrSinkFailsBeforeStartingAudit(boolean missingContext) {
        assertThrows(NullPointerException.class, () -> executor.query(missingContext ? null : context(1001, "missing"), missingContext ? sink : null));
        verifyNoInteractions(calls, queries);
    }
}
