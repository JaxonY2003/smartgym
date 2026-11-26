package com.jaxon.smart_gym.agent.internal.tool;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.execution.ToolExecutionException;
import org.springframework.http.HttpStatus;

import com.jaxon.smart_gym.agent.internal.entity.AgentRun;
import com.jaxon.smart_gym.agent.internal.model.AgentExecutionLease;
import com.jaxon.smart_gym.agent.internal.model.AgentTaskExecution;
import com.jaxon.smart_gym.agent.internal.model.AgentToolExecutionContext;
import com.jaxon.smart_gym.agent.internal.service.AgentExecutionLostException;
import com.jaxon.smart_gym.agent.internal.service.AgentToolCallService;
import com.jaxon.smart_gym.common.exception.BusinessException;

import tools.jackson.databind.json.JsonMapper;

class RecentWorkoutToolsTests {

    private static final LocalDate REFERENCE_DATE =
            LocalDate.of(2026, 11, 20);

    private final JsonMapper json =
            JsonMapper.builder().build();

    private AgentToolCallService toolCalls;

    private RecentWorkoutQueryService queryService;

    private RecentWorkoutTools tools;

    private ToolCallback callback;

    private AgentToolExecutionContext executionContext;

    private ToolContext toolContext;

    @BeforeEach
    void setUp() {
        toolCalls = mock(AgentToolCallService.class);
        queryService = mock(RecentWorkoutQueryService.class);
        ToolTraceTestSupport.stubLifecycle(toolCalls);

        var executor = new RecentWorkoutToolExecutor(
                toolCalls,
                queryService);

        tools = new RecentWorkoutTools(executor);

        ToolCallback[] callbacks = ToolCallbacks.from(tools);

        assertEquals(1, callbacks.length);
        callback = callbacks[0];

        executionContext = context(1001L);
        toolContext = toolContext(executionContext);
    }

    @Test
    void schemaExposesOnlyTwoOptionalBusinessParameters() {
        var definition = callback.getToolDefinition();
        var schema = json.readTree(definition.inputSchema());

        assertEquals(
                RecentWorkoutTools.TOOL_NAME,
                definition.name());

        Set<String> propertyNames = schema.path("properties")
                .properties()
                .stream()
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());

        assertEquals(
                Set.of("lookbackDays", "limit"),
                propertyNames);

        // 没有必填参数；required 缺失或空数组都满足该断言。
        assertEquals(0, schema.path("required").size());

        String schemaText = definition.inputSchema();

        for (String serverField : List.of(
                "userId",
                "runId",
                "executionToken",
                "referenceDateUtc",
                "toolContext")) {

            assertFalse(
                    schemaText.contains(serverField),
                    serverField);
        }

        assertFalse(callback.getToolMetadata().returnDirect());
    }

    @Test
    void callbackUsesTrustedContextAndSerializesQueryResult() {
        when(queryService.query(
                1001L,
                REFERENCE_DATE,
                7,
                5))
                .thenReturn(oneWorkout());

        String output = callback.call(
                """
                {
                  "lookbackDays": 7,
                  "limit": 5
                }
                """,
                toolContext);

        var result = json.readTree(output);

        assertEquals(
                "2026-11-14",
                result.path("from").asString());

        assertEquals(
                "2026-11-20",
                result.path("to").asString());

        assertEquals(
                "UTC",
                result.path("queryTimezone").asString());

        assertEquals(
                "COMPLETED",
                result.path("sessionStatus").asString());

        assertEquals(1L, result.path("total").longValue());
        assertEquals(1, result.path("returnedCount").intValue());
        assertFalse(result.path("truncated").booleanValue());

        var item = result.path("items").get(0);

        assertEquals(81L, item.path("sessionId").longValue());
        assertEquals(45L, item.path("durationMinutes").longValue());

        assertEquals(
                0,
                new BigDecimal("1250.50").compareTo(
                        item.path("totalVolumeKg").decimalValue()));

        // 回调仍然经过已经验收的执行器。
        var order = inOrder(toolCalls, queryService);

        order.verify(toolCalls).start(eq(executionContext), eq(RecentWorkoutTools.TOOL_NAME), anyMap());

        order.verify(queryService)
                .query(1001L, REFERENCE_DATE, 7, 5);

        order.verify(toolCalls).succeed(eq(executionContext), any(), anyMap(), anyInt());

        order.verifyNoMoreInteractions();

        // 工具结果不包含执行上下文。
        assertFalse(output.contains(executionContext.executionToken()));
        assertFalse(result.has("userId"));
        assertFalse(result.has("runId"));
        assertFalse(result.has("executionToken"));
    }

    @Test
    void omittedParametersUseSharedDefaultsInExecutor() {
        when(queryService.query(
                1001L,
                REFERENCE_DATE,
                7,
                5))
                .thenReturn(emptyResult());

        String output = callback.call("{}", toolContext);

        assertEquals(
                0,
                json.readTree(output).path("items").size());

        // 执行器和查询适配器复用同一组默认常量。
        verify(queryService).query(
                1001L,
                REFERENCE_DATE,
                7,
                5);

        verify(toolCalls).start(eq(executionContext), eq(RecentWorkoutTools.TOOL_NAME), anyMap());
        verify(toolCalls).succeed(eq(executionContext), any(), anyMap(), anyInt());
    }

    @Test
    void identityFieldsInToolJsonCannotReplaceServerContext() {
        when(queryService.query(
                1001L,
                REFERENCE_DATE,
                7,
                5))
                .thenReturn(emptyResult());

        callback.call(
                """
                {
                  "lookbackDays": 7,
                  "limit": 5,
                  "userId": 2002,
                  "runId": "forged-run",
                  "executionToken": "forged-token",
                  "referenceDateUtc": "2000-01-01",
                  "toolContext": {
                    "userId": 2002
                  }
                }
                """,
                toolContext);

        verify(queryService).query(
                1001L,
                REFERENCE_DATE,
                7,
                5);

        verify(toolCalls).start(eq(executionContext), eq(RecentWorkoutTools.TOOL_NAME), anyMap());
        verify(toolCalls).succeed(eq(executionContext), any(), anyMap(), anyInt());

        verifyNoMoreInteractions(queryService, toolCalls);
    }

    @Test
    void serverContextMapIsImmutableAndRejectsNullContext() {
        Map<String, Object> values =
                AgentToolContextSupport.toMap(executionContext);

        assertEquals(2, values.size());

        assertSame(
                executionContext,
                AgentToolContextSupport.requireExecution(
                        new ToolContext(values)));

        assertThrows(
                UnsupportedOperationException.class,
                () -> values.put("anotherKey", "anotherValue"));

        assertThrows(
                IllegalStateException.class,
                () -> AgentToolContextSupport.toMap(null));
    }

    @Test
    void frameworkRejectsAbsentOrEmptyToolContext() {
        assertThrows(
                IllegalArgumentException.class,
                () -> callback.call("{}"));

        assertThrows(
                IllegalArgumentException.class,
                () -> callback.call(
                        "{}",
                        new ToolContext(Map.of())));

        verifyNoInteractions(toolCalls, queryService);
    }

    @Test
    void missingOrMistypedExecutionContextPreventsQuery() {
        var missing = assertThrows(
                ToolExecutionException.class,
                () -> callback.call(
                        "{}",
                        new ToolContext(Map.of(
                                "unrelatedKey",
                                "unrelatedValue"))));

        assertInstanceOf(
                IllegalStateException.class,
                missing.getCause());

        var wrongType = assertThrows(
                ToolExecutionException.class,
                () -> callback.call(
                        "{}",
                        new ToolContext(Map.of(
                                AgentToolContextSupport.EXECUTION_CONTEXT_KEY,
                                "not-an-execution-context"))));

        assertInstanceOf(
                IllegalStateException.class,
                wrongType.getCause());

        assertThrows(
                IllegalStateException.class,
                () -> AgentToolContextSupport.requireExecution(null));

        verifyNoInteractions(toolCalls, queryService);
    }

    @Test
    void malformedJsonNeverReachesExecutor() {
        assertThrows(
                ToolExecutionException.class,
                () -> callback.call("{broken", toolContext));

        verifyNoInteractions(toolCalls, queryService);
    }

    @Test
    void businessErrorRemainsAvailableAsCallbackCause() {
        var failure = new BusinessException(
                "VALIDATION_ERROR",
                "查询天数必须在 1 到 30 之间",
                HttpStatus.BAD_REQUEST);

        when(queryService.query(
                1001L,
                REFERENCE_DATE,
                31,
                5))
                .thenThrow(failure);

        var error = assertThrows(
                ToolExecutionException.class,
                () -> callback.call(
                        """
                        {
                          "lookbackDays": 31,
                          "limit": 5
                        }
                        """,
                        toolContext));

        assertSame(failure, error.getCause());

        verify(toolCalls).start(eq(executionContext), eq(RecentWorkoutTools.TOOL_NAME), anyMap());
        verify(toolCalls).fail(eq(executionContext), any(), anyInt());

        verify(queryService)
                .query(1001L, REFERENCE_DATE, 31, 5);

        verifyNoMoreInteractions(toolCalls, queryService);
    }

    @Test
    void leaseLossBeforeQueryPreventsWorkoutRead() {
        var lost = new AgentExecutionLostException(
                executionContext.runId());

        doThrow(lost).when(toolCalls).start(eq(executionContext), anyString(), anyMap());

        var error = assertThrows(
                ToolExecutionException.class,
                () -> callback.call(
                        """
                        {
                          "lookbackDays": 7,
                          "limit": 5
                        }
                        """,
                        toolContext));

        assertSame(lost, error.getCause());
        verifyNoInteractions(queryService);
    }

    @Test
    void leaseLossAfterQueryPreventsReturningToolResult() {
        var lost = new AgentExecutionLostException(
                executionContext.runId());

        when(queryService.query(
                1001L,
                REFERENCE_DATE,
                7,
                5))
                .thenReturn(oneWorkout());

        doThrow(lost).when(toolCalls).succeed(eq(executionContext), any(), anyMap(), anyInt());

        var error = assertThrows(
                ToolExecutionException.class,
                () -> callback.call(
                        """
                        {
                          "lookbackDays": 7,
                          "limit": 5
                        }
                        """,
                        toolContext));

        assertSame(lost, error.getCause());

        verify(queryService)
                .query(1001L, REFERENCE_DATE, 7, 5);

        verify(toolCalls).start(eq(executionContext), eq(RecentWorkoutTools.TOOL_NAME), anyMap());
        verify(toolCalls).succeed(eq(executionContext), any(), anyMap(), anyInt());
    }

    @Test
    void sharedToolObjectUsesContextFromEachInvocation() {
        for (long userId : List.of(1001L, 2002L)) {
            var currentContext = context(userId);

            when(queryService.query(
                    userId,
                    REFERENCE_DATE,
                    7,
                    5))
                    .thenReturn(emptyResult());

            callback.call(
                    """
                    {
                      "lookbackDays": 7,
                      "limit": 5
                    }
                    """,
                    toolContext(currentContext));

            verify(queryService).query(
                    userId,
                    REFERENCE_DATE,
                    7,
                    5);

            verify(toolCalls).start(eq(currentContext), anyString(), anyMap());
            verify(toolCalls).succeed(eq(currentContext), any(), anyMap(), anyInt());
        }
    }

    private AgentToolExecutionContext context(long userId) {
        var run = new AgentRun();

        run.setId("run-tool-" + userId);
        run.setUserId(userId);
        run.setCreatedAt(
                LocalDateTime.of(2026, 11, 20, 23, 59));

        var lease = new AgentExecutionLease(
                userId,
                run.getId(),
                "test-execution-token-" + userId);

        return AgentToolExecutionContext.from(
                new AgentTaskExecution(run, lease, null));
    }

    private ToolContext toolContext(
            AgentToolExecutionContext context) {

        return new ToolContext(
                AgentToolContextSupport.toMap(context));
    }

    private RecentWorkoutQueryService.Result emptyResult() {
        return new RecentWorkoutQueryService.Result(
                REFERENCE_DATE.minusDays(6),
                REFERENCE_DATE,
                "UTC",
                "COMPLETED",
                0L,
                0,
                false,
                List.of());
    }

    private RecentWorkoutQueryService.Result oneWorkout() {
        var item = new RecentWorkoutQueryService.Item(
                81L,
                OffsetDateTime.parse("2026-11-19T08:00:00Z"),
                45L,
                new BigDecimal("1250.50"));

        return new RecentWorkoutQueryService.Result(
                REFERENCE_DATE.minusDays(6),
                REFERENCE_DATE,
                "UTC",
                "COMPLETED",
                1L,
                1,
                false,
                List.of(item));
    }
}