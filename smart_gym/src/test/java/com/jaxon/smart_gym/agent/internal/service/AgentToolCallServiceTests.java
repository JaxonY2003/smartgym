package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.agent.internal.dto.AgentToolCallResponse;
import com.jaxon.smart_gym.agent.internal.entity.AgentToolCall;
import com.jaxon.smart_gym.agent.internal.mapper.AgentToolCallMapper;
import com.jaxon.smart_gym.agent.internal.model.AgentToolExecutionContext;
import tools.jackson.databind.json.JsonMapper;

class AgentToolCallServiceTests {
    private final AgentToolCallMapper mapper = mock(AgentToolCallMapper.class);
    private final AgentExecutionGuard guard = mock(AgentExecutionGuard.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final AgentToolCallService service = new AgentToolCallService(mapper, guard, json);
    private final AgentToolExecutionContext context = context();
    private final AgentToolCallResponse started = new AgentToolCallResponse(
            "run-trace", "tool-trace", "getRecentCompletedWorkouts", "running", null, "正在查询近期训练记录");

    @Test void startLocksBeforeInsertAndProducesIndependentIdAndSafeDto() {
        when(mapper.insert(any(AgentToolCall.class))).thenReturn(1);
        var first = service.start(context, started.tool(), Map.of("lookbackDays", 7));
        var second = service.start(context, started.tool(), Map.of("lookbackDays", 7));
        assertNotEquals(first.toolCallId(), second.toolCallId());
        assertTrue(first.toolCallId().matches("tool_[0-9a-f]{32}"));
        assertEquals("running", first.status());
        assertNull(first.durationMs());
        var call = ArgumentCaptor.forClass(AgentToolCall.class);
        var order = inOrder(guard, mapper);
        order.verify(guard).lock(1001L, context.runId(), context.executionToken());
        order.verify(mapper).insert(call.capture());
        assertEquals("RUNNING", call.getValue().getStatus());
        assertEquals(7, json.readTree(call.getValue().getRequestJson()).get("lookbackDays").intValue());
        assertNotNull(call.getValue().getCreatedAt());
        assertEquals(call.getValue().getCreatedAt(), call.getValue().getUpdatedAt());
        assertFalse(json.writeValueAsString(first).contains("private-execution-token"));
    }

    @Test void insertFailureCannotProduceRunningEventDto() {
        assertThrows(IllegalStateException.class, () -> service.start(context, started.tool(), Map.of()));
    }

    @Test void lostLeaseStopsInsert() {
        var lost = new AgentExecutionLostException(context.runId());
        doThrow(lost).when(guard).lock(1001L, context.runId(), context.executionToken());
        assertSame(lost, assertThrows(AgentExecutionLostException.class, () -> service.start(context, started.tool(), Map.of())));
        verifyNoInteractions(mapper);
    }

    @Test void successUsesConditionalUpdateAndNormalizesNegativeDuration() {
        when(mapper.finishRunning(anyString(), anyString(), anyString(), anyString(), anyString(), isNull(), anyInt())).thenReturn(1);
        var result = service.succeed(context, started, Map.of("summary", "共 2 条"), -10);
        assertEquals("success", result.status());
        assertEquals(0L, result.durationMs());
        verify(guard).lock(1001L, context.runId(), context.executionToken());
        verify(mapper).finishRunning(context.runId(), started.toolCallId(), started.tool(), "SUCCESS", "{\"summary\":\"共 2 条\"}", null, 0);
    }

    @Test void failPersistsOnlyFixedSafeMessage() {
        when(mapper.finishRunning(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyInt())).thenReturn(1);
        var result = service.fail(context, started, 17);
        assertEquals("failed", result.status());
        assertEquals(17L, result.durationMs());
        assertEquals("查询训练记录失败，请稍后重试", result.summary());
        verify(mapper).finishRunning(context.runId(), started.toolCallId(), started.tool(), "FAILED",
                "{\"summary\":\"查询训练记录失败，请稍后重试\"}", result.summary(), 17);
    }

    @Test void sameRunIsRequiredBeforeLeaseLockOrUpdate() {
        var foreign = new AgentToolCallResponse("other-run", started.toolCallId(), started.tool(), "running", null, "");
        assertThrows(IllegalStateException.class, () -> service.fail(context, foreign, 1));
        verifyNoInteractions(guard, mapper);
    }

    @Test void duplicateOrMissingFinishCannotReportSuccess() {
        assertThrows(IllegalStateException.class, () -> service.succeed(context, started, Map.of("summary", "完成"), 1));
        verify(mapper).finishRunning(eq(context.runId()), eq(started.toolCallId()), eq(started.tool()), eq("SUCCESS"), anyString(), isNull(), eq(1));
    }

    @ParameterizedTest @ValueSource(strings = {"", " ", "\n"})
    void blankSuccessSummaryIsRejectedBeforeDatabase(String summary) {
        assertThrows(IllegalArgumentException.class, () -> service.succeed(context, started, Map.of("summary", summary), 1));
        verifyNoInteractions(guard, mapper);
    }

    @Test void nonTextOrMissingSuccessSummaryIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> service.succeed(context, started, Map.of("summary", 2), 1));
        assertThrows(IllegalArgumentException.class, () -> service.succeed(context, started, Map.of(), 1));
        verifyNoInteractions(guard, mapper);
    }

    @ParameterizedTest @NullAndEmptySource @ValueSource(strings = {" ", "{broken", "{}", "{\"summary\":123}", "{\"summary\":\" \"}"})
    void incompleteSuccessJsonReturnsSafeFallback(String responseJson) {
        var row = row("SUCCESS"); row.setResponseJson(responseJson);
        when(mapper.selectOwnedForRun(1001L, context.runId())).thenReturn(List.of(row));
        assertEquals("查询完成", service.listOwned(1001L, context.runId()).getFirst().summary());
    }

    @Test void listOwnedForwardsIdentityAndPreservesOrderingAndLowercaseStatus() {
        var running = row("RUNNING");
        var success = row("SUCCESS"); success.setResponseJson("{\"summary\":\"共 2 条\"}"); success.setDurationMs(0);
        var failed = row("FAILED"); failed.setErrorMessage("本次查询随任务结束而中断");
        when(mapper.selectOwnedForRun(1001L, context.runId())).thenReturn(List.of(running, success, failed));
        var result = service.listOwned(1001L, context.runId());
        assertEquals(List.of("running", "success", "failed"), result.stream().map(AgentToolCallResponse::status).toList());
        assertEquals(0L, result.get(1).durationMs());
        assertEquals("共 2 条", result.get(1).summary());
        assertEquals("本次查询随任务结束而中断", result.get(2).summary());
        verifyNoInteractions(guard);
    }

    @Test void failedRowWithoutErrorUsesSafeFallback() {
        when(mapper.selectOwnedForRun(1001L, context.runId())).thenReturn(List.of(row("FAILED")));
        assertEquals("查询训练记录失败，请稍后重试", service.listOwned(1001L, context.runId()).getFirst().summary());
    }

    @Test void allWritesAreIndependentBoundedTransactionsAndReadIsReadOnly() throws Exception {
        for (String method : List.of("start", "succeed", "fail")) {
            var metadata = java.util.Arrays.stream(AgentToolCallService.class.getDeclaredMethods())
                    .filter(m -> m.getName().equals(method)).findFirst().orElseThrow().getAnnotation(Transactional.class);
            assertEquals(Propagation.REQUIRES_NEW, metadata.propagation());
            assertEquals(3, metadata.timeout());
        }
        assertTrue(AgentToolCallService.class.getMethod("listOwned", Long.class, String.class)
                .getAnnotation(Transactional.class).readOnly());
    }

    @ParameterizedTest @ValueSource(strings = {"getMyFitnessProfile", "futureReadOnlyTool"})
    void persistedProfileAndUnknownToolRowsUseCorrectSafeRunningAndFailureSummaries(String tool) {
        var running = row("RUNNING"); running.setToolName(tool);
        var failed = row("FAILED"); failed.setToolName(tool);
        when(mapper.selectOwnedForRun(1001L, context.runId())).thenReturn(List.of(running, failed));
        var result = service.listOwned(1001L, context.runId());
        assertEquals(tool.equals("getMyFitnessProfile") ? "正在读取健康档案与训练目标" : "正在查询个人数据", result.getFirst().summary());
        assertEquals(tool.equals("getMyFitnessProfile") ? "读取健康档案失败，请稍后重试" : "读取个人数据失败，请稍后重试", result.getLast().summary());
        verifyNoInteractions(guard);
    }

    @Test void profileFailurePersistsFixedSafeMessageWithOriginalToolIdentity() {
        var profile = new AgentToolCallResponse(context.runId(), "tool-profile", "getMyFitnessProfile", "running", null, "ignored");
        when(mapper.finishRunning(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyInt())).thenReturn(1);
        var result = service.fail(context, profile, 0);
        assertEquals("读取健康档案失败，请稍后重试", result.summary()); assertEquals(0L, result.durationMs());
        verify(mapper).finishRunning(context.runId(), "tool-profile", "getMyFitnessProfile", "FAILED",
                "{\"summary\":\"读取健康档案失败，请稍后重试\"}", result.summary(), 0);
    }

    private AgentToolExecutionContext context() {
        var run = new com.jaxon.smart_gym.agent.internal.entity.AgentRun();
        run.setId("run-trace"); run.setUserId(1001L); run.setCreatedAt(LocalDate.of(2026, 11, 20).atStartOfDay());
        return AgentToolExecutionContext.from(new com.jaxon.smart_gym.agent.internal.model.AgentTaskExecution(run,
                new com.jaxon.smart_gym.agent.internal.model.AgentExecutionLease(1001L, "run-trace", "private-execution-token"), null));
    }
    private AgentToolCall row(String status) {
        var row = new AgentToolCall();
        row.setRunId(context.runId()); row.setToolCallId(started.toolCallId()); row.setToolName(started.tool()); row.setStatus(status);
        return row;
    }
}
