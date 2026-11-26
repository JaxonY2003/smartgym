package com.jaxon.smart_gym.agent.internal.gateway;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.execution.ToolExecutionException;
import org.springframework.http.HttpStatus;

import com.jaxon.smart_gym.agent.internal.service.AgentExecutionLostException;
import com.jaxon.smart_gym.common.exception.BusinessException;

class AgentQaModelErrorsTests {
    private static final ToolDefinition TOOL = ToolDefinition.builder()
            .name("getRecentCompletedWorkouts").description("local test").inputSchema("{}").build();

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 4})
    void findsOriginalLostLeaseEvenWhenWrappedByToolAndBusinessExceptions(int depth) {
        var lost = new AgentExecutionLostException("run-local");
        Throwable error = lost;
        for (int i = 0; i < depth; i++) error = new ToolExecutionException(TOOL, error);
        var business = new BusinessException("OUTER", "outer");
        business.initCause(error);
        assertSame(lost, AgentQaModelErrors.translate(business));
    }

    @Test
    void preservesNestedBusinessExceptionInsteadOfReturningToolFailure() {
        var expected = new BusinessException("VALIDATION_ERROR", "参数错误", HttpStatus.BAD_REQUEST);
        assertSame(expected, AgentQaModelErrors.translate(new RuntimeException(new ToolExecutionException(TOOL, expected))));
    }

    @Test
    void unknownToolFailureHasSafeCodeMessageAndOriginalCause() {
        var original = new RuntimeException(new ToolExecutionException(TOOL, new IllegalStateException("private-sql-details")));
        var error = assertInstanceOf(BusinessException.class, AgentQaModelErrors.translate(original));
        assertEquals("AGENT_TOOL_EXECUTION_FAILED", error.getCode());
        assertEquals(HttpStatus.BAD_GATEWAY, error.getStatus());
        assertEquals("读取个人数据失败，请稍后重试", error.getMessage());
        assertSame(original, error.getCause());
    }

    @ParameterizedTest
    @MethodSource("com.jaxon.smart_gym.agent.internal.gateway.AgentModelErrorsTests#modelFailures")
    void existingModelErrorSemanticsSurviveQaBoundary(Throwable cause, String code, HttpStatus status) {
        var original = new RuntimeException("private-provider-details", cause);
        var error = assertInstanceOf(BusinessException.class, AgentQaModelErrors.translate(original));
        assertEquals(code, error.getCode());
        assertEquals(status, error.getStatus());
        assertSame(original, error.getCause());
        assertFalse(error.getMessage().contains("private-provider-details"));
    }

    @ParameterizedTest
    @MethodSource("com.jaxon.smart_gym.agent.internal.gateway.AgentModelErrorsTests#quotaFailures")
    void quotaErrorsRemainQuotaErrors(Throwable cause) {
        var error = assertInstanceOf(BusinessException.class, AgentQaModelErrors.translate(new RuntimeException(cause)));
        assertEquals("MODEL_QUOTA_EXHAUSTED", error.getCode());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, error.getStatus());
    }

    @Test
    void cyclicCauseChainTerminatesWithoutLosingToolFailureMeaning() {
        var first = new RuntimeException("first");
        var tool = new ToolExecutionException(TOOL, first);
        first.initCause(tool);
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            var error = assertInstanceOf(BusinessException.class, AgentQaModelErrors.translate(first));
            assertEquals("AGENT_TOOL_EXECUTION_FAILED", error.getCode());
        });
    }
}
