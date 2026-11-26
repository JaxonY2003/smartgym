package com.jaxon.smart_gym.agent.internal.gateway;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.codec.DecodingException;
import org.springframework.http.HttpStatus;

import com.jaxon.smart_gym.common.exception.BusinessException;
import com.openai.core.JsonField;
import com.openai.core.http.Headers;
import com.openai.errors.BadRequestException;
import com.openai.errors.InternalServerException;
import com.openai.errors.OpenAIInvalidDataException;
import com.openai.errors.OpenAIIoException;
import com.openai.errors.RateLimitException;
import com.openai.errors.UnauthorizedException;
import com.openai.models.ErrorObject;

class AgentModelErrorsTests {
    static Stream<Arguments> modelFailures() {
        return Stream.of(
                Arguments.of(new ConnectException("unreachable"), "MODEL_UNAVAILABLE", HttpStatus.BAD_GATEWAY),
                Arguments.of(new SocketTimeoutException("timeout"), "MODEL_UNAVAILABLE", HttpStatus.GATEWAY_TIMEOUT),
                Arguments.of(new TimeoutException("timeout"), "MODEL_UNAVAILABLE", HttpStatus.GATEWAY_TIMEOUT),
                Arguments.of(new OpenAIIoException("network"), "MODEL_UNAVAILABLE", HttpStatus.BAD_GATEWAY),
                Arguments.of(UnauthorizedException.builder().headers(com.openai.core.http.Headers.builder().build()).build(), "MODEL_AUTH_FAILED", HttpStatus.BAD_GATEWAY),
                Arguments.of(new OpenAIInvalidDataException("bad json"), "AGENT_OUTPUT_INVALID", HttpStatus.BAD_GATEWAY),
                Arguments.of(new DecodingException("bad format"), "AGENT_OUTPUT_INVALID", HttpStatus.BAD_GATEWAY),
                Arguments.of(new InterruptedException("shutdown"), "AGENT_INTERRUPTED", HttpStatus.CONFLICT),
                Arguments.of(new CancellationException("explicit cancel"), "AGENT_INTERRUPTED", HttpStatus.CONFLICT),
                Arguments.of(new IllegalStateException("bug"), "AGENT_EXECUTION_FAILED", HttpStatus.INTERNAL_SERVER_ERROR),
                Arguments.of(RateLimitException.builder().headers(headers()).error(providerError("Too many requests", "rate_limit_exceeded", "rate_limit_error")).build(),
                        "MODEL_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE),
                Arguments.of(badRequest(providerError("Invalid request parameter", "invalid_parameter", "invalid_request_error")),
                        "AGENT_EXECUTION_FAILED", HttpStatus.INTERNAL_SERVER_ERROR),
                Arguments.of(BadRequestException.builder().headers(headers()).build(),
                        "AGENT_EXECUTION_FAILED", HttpStatus.INTERNAL_SERVER_ERROR),
                Arguments.of(badRequest(providerError("Invalid prompt quoting: You have insufficient credits to make this request.", null, "invalid_request_error")),
                        "AGENT_EXECUTION_FAILED", HttpStatus.INTERNAL_SERVER_ERROR),
                Arguments.of(new IllegalStateException("You have insufficient credits to make this request."),
                        "AGENT_EXECUTION_FAILED", HttpStatus.INTERNAL_SERVER_ERROR),
                Arguments.of(UnauthorizedException.builder().headers(headers()).error(providerError("You have insufficient credits to make this request.", "insufficient_quota", "insufficient_quota")).build(),
                        "MODEL_AUTH_FAILED", HttpStatus.BAD_GATEWAY),
                Arguments.of(InternalServerException.builder().statusCode(500).headers(headers()).error(providerError("You have insufficient credits to make this request.", "insufficient_quota", "insufficient_quota")).build(),
                        "MODEL_UNAVAILABLE", HttpStatus.BAD_GATEWAY));
    }

    @ParameterizedTest
    @MethodSource("modelFailures")
    void recognizesNestedCausesWithoutLeakingMessages(Throwable cause, String code, HttpStatus status) {
        var original = new RuntimeException("sensitive provider detail", new RuntimeException(cause));
        var actual = AgentModelErrors.translate(original);
        assertEquals(code, actual.getCode());
        assertEquals(status, actual.getStatus());
        assertSame(original, actual.getCause());
        assertFalse(actual.getMessage().contains("sensitive provider detail"));
    }

    static Stream<Throwable> quotaFailures() {
        return Stream.of(
                // 复现控制台实际出现的 400 响应；不触发真实供应商请求。
                badRequest(providerError(
                        "You have insufficient credits to make this request. Please purchase more credits to continue using the service.",
                        null, "invalid_request_error")),
                badRequest(providerError("Account quota exhausted", "insufficient_quota", "billing_error")),
                badRequest(providerError("Account quota exhausted", null, "insufficient_quota")),
                RateLimitException.builder().headers(headers())
                        .error(providerError("Account quota exhausted", "insufficient_quota", "billing_error")).build(),
                RateLimitException.builder().headers(headers())
                        .error(providerError("Account quota exhausted", null, "insufficient_quota")).build(),
                // 兼容错误响应 code/type 为空的情况，解析错误字段不应再抛异常。
                badRequest(ErrorObject.builder().code((String) null).param((String) null)
                        .type(JsonField.ofNullable(null)).message("You have insufficient credits to make this request.").build()));
    }

    @ParameterizedTest
    @MethodSource("quotaFailures")
    void identifiesQuotaExhaustionAndKeepsProviderDetailsOutOfThePublicMessage(Throwable cause) {
        for (Throwable original : new Throwable[] { cause, new RuntimeException("private provider detail", cause) }) {
            BusinessException actual = AgentModelErrors.translate(original);

            assertEquals("MODEL_QUOTA_EXHAUSTED", actual.getCode());
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, actual.getStatus());
            assertEquals("智能服务额度不足，请联系管理员处理", actual.getMessage());
            assertSame(original, actual.getCause());
        }
    }

    private static Headers headers() {
        return Headers.builder().build();
    }

    private static ErrorObject providerError(String message, String code, String type) {
        return ErrorObject.builder().message(message).code(code).param((String) null).type(type).build();
    }

    private static BadRequestException badRequest(ErrorObject error) {
        return BadRequestException.builder().headers(headers()).error(error).build();
    }

    @Test
    void preservesBusinessErrorWithoutAssigningItselfAsCause() {
        var original = new BusinessException("AGENT_OUTPUT_INVALID", "empty", HttpStatus.BAD_GATEWAY);
        assertSame(original, AgentModelErrors.translate(original));
        assertNull(original.getCause());
    }

    @Test
    void cancellationDoesNotSetThreadInterruptFlag() {
        assertFalse(Thread.currentThread().isInterrupted());
        AgentModelErrors.translate(new CancellationException());
        assertFalse(Thread.currentThread().isInterrupted());
    }

    @Test
    void cyclicCauseChainCannotHangTheClassifier() {
        var first = new IOException("first");
        var second = new RuntimeException("second", first);
        first.initCause(second);
        var actual = AgentModelErrors.translate(second);
        assertEquals("MODEL_UNAVAILABLE", actual.getCode());
    }
}
