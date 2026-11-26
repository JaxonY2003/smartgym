package com.jaxon.smart_gym.agent.internal.tool;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;

import com.jaxon.smart_gym.agent.internal.dto.AgentToolCallResponse;
import com.jaxon.smart_gym.agent.internal.entity.AgentRun;
import com.jaxon.smart_gym.agent.internal.model.AgentExecutionLease;
import com.jaxon.smart_gym.agent.internal.model.AgentTaskExecution;
import com.jaxon.smart_gym.agent.internal.model.AgentToolExecutionContext;
import com.jaxon.smart_gym.agent.internal.service.AgentExecutionLostException;
import com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink;
import com.jaxon.smart_gym.agent.internal.service.AgentToolCallService;
import com.jaxon.smart_gym.common.exception.BusinessException;

class RecentWorkoutToolExecutorTests {
    private static final LocalDate REFERENCE = LocalDate.of(2026, 11, 20);
    private final AgentToolCallService calls = mock(AgentToolCallService.class);
    private final RecentWorkoutQueryService queries = mock(RecentWorkoutQueryService.class);
    private final RecentWorkoutToolExecutor executor = new RecentWorkoutToolExecutor(calls, queries);
    private final List<AgentToolCallResponse> events = new ArrayList<>();
    private final AgentRunEventSink sink = (name, value) -> {
        assertEquals("tool_call", name);
        events.add((AgentToolCallResponse) value);
    };

    @BeforeEach void setup() { ToolTraceTestSupport.stubLifecycle(calls); }

    @Test void commitsLifecycleInOrderAndReturnsUnchangedQueryResult() {
        var context = context(1001L);
        var result = result();
        when(queries.query(1001L, REFERENCE, 7, 5)).thenReturn(result);
        assertSame(result, executor.query(context, 7, 5, sink));
        var order = inOrder(calls, queries);
        order.verify(calls).start(eq(context), eq(RecentWorkoutTools.TOOL_NAME), anyMap());
        order.verify(queries).query(1001L, REFERENCE, 7, 5);
        order.verify(calls).succeed(eq(context), any(), anyMap(), anyInt());
        order.verifyNoMoreInteractions();
        assertEquals(List.of("running", "success"), events.stream().map(AgentToolCallResponse::status).toList());
        assertEquals(events.getFirst().toolCallId(), events.getLast().toolCallId());
        assertTrue(events.getLast().durationMs() >= 0);
    }

    @Test void appliesSharedDefaultsToQueryAndAudit() {
        var context = context(1001L);
        when(queries.query(1001L, REFERENCE, 7, 5)).thenReturn(result());
        executor.query(context, null, null);
        verify(queries).query(1001L, REFERENCE, 7, 5);
        verify(calls).start(context, RecentWorkoutTools.TOOL_NAME, Map.of(
                "lookbackDays", 7, "limit", 5, "referenceDateUtc", "2026-11-20", "queryTimezone", "UTC"));
    }

    @Test void rejectsMissingContextBeforeAnyCollaborators() {
        assertThrows(NullPointerException.class, () -> executor.query(null, 7, 5));
        verifyNoInteractions(calls, queries);
    }

    @Test void rejectsMissingEventSinkBeforeAnyCollaborators() {
        assertThrows(NullPointerException.class, () -> executor.query(context(1001L), 7, 5, null));
        verifyNoInteractions(calls, queries);
    }

    @Test void leaseLossAtStartPreventsQueryAndEvents() {
        var context = context(1001L);
        var lost = new AgentExecutionLostException(context.runId());
        doThrow(lost).when(calls).start(eq(context), anyString(), anyMap());
        assertSame(lost, assertThrows(AgentExecutionLostException.class, () -> executor.query(context, 7, 5, sink)));
        verifyNoInteractions(queries);
        assertTrue(events.isEmpty());
    }

    @Test void leaseLossAtSuccessPreventsReturningQueryResult() {
        var context = context(1001L);
        var lost = new AgentExecutionLostException(context.runId());
        when(queries.query(1001L, REFERENCE, 7, 5)).thenReturn(result());
        doThrow(lost).when(calls).succeed(eq(context), any(), anyMap(), anyInt());
        assertSame(lost, assertThrows(AgentExecutionLostException.class, () -> executor.query(context, 7, 5, sink)));
        verify(calls, never()).fail(any(), any(), anyInt());
        assertEquals(List.of("running"), events.stream().map(AgentToolCallResponse::status).toList());
    }

    @Test void queryFailureRecordsSafeFailureAndPreservesOriginal() {
        var failure = new DataAccessResourceFailureException("jdbc:mysql://private password=secret");
        when(queries.query(1001L, REFERENCE, 7, 5)).thenThrow(failure);
        assertSame(failure, assertThrows(DataAccessResourceFailureException.class,
                () -> executor.query(context(1001L), 7, 5, sink)));
        assertEquals(List.of("running", "failed"), events.stream().map(AgentToolCallResponse::status).toList());
        assertFalse(events.toString().contains("secret"));
        verify(calls, never()).succeed(any(), any(), anyMap(), anyInt());
    }

    @Test void parameterErrorsRemainBusinessErrorsAndAreAudited() {
        var failure = new BusinessException("VALIDATION_ERROR", "invalid range", HttpStatus.BAD_REQUEST);
        when(queries.query(1001L, REFERENCE, 31, 5)).thenThrow(failure);
        assertSame(failure, assertThrows(BusinessException.class, () -> executor.query(context(1001L), 31, 5)));
        verify(calls).fail(any(), any(), anyInt());
    }

    @Test void successPersistenceFailurePreventsResult() {
        when(queries.query(1001L, REFERENCE, 7, 5)).thenReturn(result());
        var error = new DataAccessResourceFailureException("test audit unavailable");
        doThrow(error).when(calls).succeed(any(), any(), anyMap(), anyInt());
        assertSame(error, assertThrows(DataAccessResourceFailureException.class,
                () -> executor.query(context(1001L), 7, 5, sink)));
        assertEquals(1, events.size());
    }

    @Test void directQueryLeaseLossDoesNotAttemptFailureWrite() {
        var lost = new AgentExecutionLostException("run-executor-1001");
        when(queries.query(1001L, REFERENCE, 7, 5)).thenThrow(lost);
        assertSame(lost, assertThrows(AgentExecutionLostException.class, () -> executor.query(context(1001L), 7, 5)));
        verify(calls, never()).fail(any(), any(), anyInt());
    }

    @Test void leaseLossWhileRecordingFailureTakesPriority() {
        var failure = new IllegalArgumentException("query failed");
        var lost = new AgentExecutionLostException("run-executor-1001");
        when(queries.query(1001L, REFERENCE, 7, 5)).thenThrow(failure);
        doThrow(lost).when(calls).fail(any(), any(), anyInt());
        assertSame(lost, assertThrows(AgentExecutionLostException.class, () -> executor.query(context(1001L), 7, 5)));
    }

    @Test void auditFailureIsSuppressedOnOriginalQueryError() {
        var failure = new IllegalArgumentException("query failed");
        var audit = new DataAccessResourceFailureException("audit failed");
        when(queries.query(1001L, REFERENCE, 7, 5)).thenThrow(failure);
        doThrow(audit).when(calls).fail(any(), any(), anyInt());
        assertSame(failure, assertThrows(IllegalArgumentException.class, () -> executor.query(context(1001L), 7, 5)));
        assertArrayEquals(new Throwable[] {audit}, failure.getSuppressed());
    }

    @Test void brokenEventTransportDoesNotChangeSuccessfulBusinessResult() {
        var result = result();
        when(queries.query(1001L, REFERENCE, 7, 5)).thenReturn(result);
        AgentRunEventSink disconnected = (name, data) -> { throw new IllegalStateException("closed"); };
        assertSame(result, executor.query(context(1001L), 7, 5, disconnected));
        verify(calls).succeed(any(), any(), anyMap(), anyInt());
    }

    @Test void nullQueryResultIsRecordedAsFailure() {
        assertThrows(NullPointerException.class, () -> executor.query(context(1001L), 7, 5, sink));
        assertEquals("failed", events.getLast().status());
    }

    @Test @SuppressWarnings({"rawtypes", "unchecked"})
    void successAuditContainsOnlyWhitelistedAggregateAndNoWorkoutItemsOrIdentity() {
        when(queries.query(1001L, REFERENCE, 7, 5)).thenReturn(new RecentWorkoutQueryService.Result(
                REFERENCE.minusDays(6), REFERENCE, "UTC", "COMPLETED", 12L, 5, true, List.of()));
        executor.query(context(1001L), 7, 5, sink);
        ArgumentCaptor<Map> summary = ArgumentCaptor.forClass(Map.class);
        verify(calls).succeed(any(), any(), summary.capture(), anyInt());
        assertEquals(java.util.Set.of("from", "to", "queryTimezone", "sessionStatus", "total", "returnedCount", "truncated", "summary"), summary.getValue().keySet());
        assertTrue(events.getLast().summary().contains("共 12 条，返回 5 条，结果已截断"));
        assertFalse(summary.getValue().toString().contains("executor-token"));
    }

    @Test void repeatedUsersRemainIsolated() {
        for (long userId : List.of(1001L, 2002L, 1001L)) {
            when(queries.query(userId, REFERENCE, 7, 5)).thenReturn(result());
            executor.query(context(userId), 7, 5);
        }
        var order = inOrder(queries);
        order.verify(queries).query(1001L, REFERENCE, 7, 5);
        order.verify(queries).query(2002L, REFERENCE, 7, 5);
        order.verify(queries).query(1001L, REFERENCE, 7, 5);
        order.verifyNoMoreInteractions();
    }

    private AgentToolExecutionContext context(long userId) {
        var run = new AgentRun();
        run.setId("run-executor-" + userId);
        run.setUserId(userId);
        run.setCreatedAt(LocalDateTime.of(2026, 11, 20, 23, 59));
        return AgentToolExecutionContext.from(new AgentTaskExecution(run,
                new AgentExecutionLease(userId, run.getId(), "executor-token-" + userId), null));
    }
    private RecentWorkoutQueryService.Result result() {
        return new RecentWorkoutQueryService.Result(REFERENCE.minusDays(6), REFERENCE,
                "UTC", "COMPLETED", 0L, 0, false, List.of());
    }
}
