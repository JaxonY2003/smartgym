package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;

import com.jaxon.smart_gym.agent.internal.domain.*;
import com.jaxon.smart_gym.agent.internal.dto.*;
import com.jaxon.smart_gym.common.exception.BusinessException;

class AgentTaskWorkerToolTraceTests {
    private final AgentTaskRunner runner = mock(AgentTaskRunner.class);
    private final AgentRunOrchestrator orchestrator = mock(AgentRunOrchestrator.class);
    private final AgentRunService runs = mock(AgentRunService.class);
    private final AgentTaskWorker worker = new AgentTaskWorker(runner, orchestrator, runs);
    private final List<String> names = new ArrayList<>();
    private final List<Object> payloads = new ArrayList<>();
    private final AgentRunEventSink events = (name, data) -> { names.add(name); payloads.add(data); };
    private final Runnable close = () -> names.add("close");
    private final AgentToolCallResponse call = new AgentToolCallResponse(
            "run", "tool", "getRecentCompletedWorkouts", "failed", null, "本次查询随任务结束而中断");

    @Test void successfulRunReplaysFinalToolsBeforeDoneAndCloses() {
        var detail = detail(AgentRunStatus.COMPLETED, List.of(call));
        when(runner.run(eq("run"), any())).thenReturn(new AgentRunExecutionResponse("run", "conv", "assistant", AgentRunStatus.COMPLETED, "回答", detail));
        worker.execute(7L, "run", events, close);
        assertEquals(List.of("tool_call", "done", "close"), names);
        assertSame(call, payloads.getFirst());
        verifyNoInteractions(runs);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void businessAndUnexpectedErrorsReplayStoredToolsBeforeError(boolean unexpected) {
        RuntimeException error = unexpected ? new IllegalStateException("private-diagnostic")
                : new BusinessException("AGENT_TOOL_EXECUTION_FAILED", "查询失败", HttpStatus.SERVICE_UNAVAILABLE);
        when(runner.run(eq("run"), any())).thenThrow(error);
        when(runs.getDetail(7L, "run")).thenReturn(detail(AgentRunStatus.FAILED, List.of(call)));
        worker.execute(7L, "run", events, close);
        assertEquals(List.of("tool_call", "error", "close"), names);
        assertSame(call, payloads.getFirst());
        assertFalse(payloads.toString().contains("private-diagnostic"));
    }

    @Test void snapshotReadFailureStillSendsOriginalErrorAndCloses() {
        when(runner.run(eq("run"), any())).thenThrow(new BusinessException("AGENT_TOOL_LIMIT_EXCEEDED", "达到上限", HttpStatus.BAD_REQUEST));
        when(runs.getDetail(7L, "run")).thenThrow(new IllegalStateException("db unavailable"));
        worker.execute(7L, "run", events, close);
        assertEquals(List.of("error", "close"), names);
        assertEquals("AGENT_TOOL_LIMIT_EXCEEDED", ((AgentRunEventSink.Failure) payloads.getFirst()).code());
    }

    @Test void disconnectedToolEventDoesNotSuppressFinalDoneOrClose() {
        when(runner.run(eq("run"), any())).thenReturn(new AgentRunExecutionResponse("run", "conv", "assistant", AgentRunStatus.COMPLETED, "回答", detail(AgentRunStatus.COMPLETED, List.of(call))));
        worker.execute(7L, "run", (name, data) -> {
            names.add(name);
            if (name.equals("tool_call")) throw new IllegalStateException("closed stream");
        }, close);
        assertEquals(List.of("tool_call", "done", "close"), names);
    }

    @Test void lostLeaseUsesRecoveryInsteadOfPublishingUnownedToolSnapshot() {
        when(runner.run(eq("run"), any())).thenThrow(new AgentExecutionLostException("run"));
        when(runs.getDetail(7L, "run")).thenReturn(detail(AgentRunStatus.RUNNING, List.of(call)));
        worker.execute(7L, "run", events, close);
        assertEquals(List.of("run_reused", "close"), names);
    }

    @Test void missingClaimUsesExistingRecovery() {
        when(runs.getDetail(7L, "run")).thenReturn(detail(AgentRunStatus.COMPLETED, List.of(call)));
        worker.execute(7L, "run", events, close);
        assertEquals(List.of("run_reused", "close"), names);
    }

    @Test void nullTraceListIsNormalizedAndCannotBeMutatedThroughDto() {
        assertTrue(detail(AgentRunStatus.COMPLETED, null).toolCalls().isEmpty());
        var source = new ArrayList<AgentToolCallResponse>(); source.add(call);
        var detail = detail(AgentRunStatus.COMPLETED, source);
        source.clear();
        assertEquals(List.of(call), detail.toolCalls());
        assertThrows(UnsupportedOperationException.class, () -> detail.toolCalls().clear());
    }

    private AgentRunDetailResponse detail(AgentRunStatus status, List<AgentToolCallResponse> calls) {
        return new AgentRunDetailResponse("run", "conv", status, AgentIntent.FITNESS_QA, List.of(), null, null,
                OffsetDateTime.parse("2026-11-21T00:00:00Z"), null, null, null, AgentConfirmationStatus.NOT_REQUIRED, null, calls, List.of());
    }
}
