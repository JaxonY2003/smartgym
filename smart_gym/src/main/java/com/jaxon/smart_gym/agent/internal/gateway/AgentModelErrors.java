package com.jaxon.smart_gym.agent.internal.gateway;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;

import org.springframework.core.codec.DecodingException;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import com.jaxon.smart_gym.common.exception.BusinessException;
import com.openai.core.JsonField;
import com.openai.core.JsonValue;
import com.openai.errors.OpenAIInvalidDataException;
import com.openai.errors.OpenAIIoException;
import com.openai.errors.OpenAIServiceException;

/** 模型调用边界的错误翻译，不向前端暴露供应商响应、密钥或请求内容。 */
public final class AgentModelErrors {

    private AgentModelErrors() {
    }

    public static BusinessException translate(Throwable error) {
        BusinessException business = findCause(error, BusinessException.class);
        if (business != null) {
            return business;
        }

        BusinessException translated;
        if (findCause(error, InterruptedException.class) != null
                || findCause(error, CancellationException.class) != null) {
            translated = new BusinessException(
                    "AGENT_INTERRUPTED", "任务被中断，请稍后重试", HttpStatus.CONFLICT);
        } else {
            translated = translateProviderError(error);
        }
        translated.initCause(error);
        return translated;
    }

    private static BusinessException translateProviderError(Throwable error) {
        Integer status = providerStatus(error);
        if (status != null && (status == 401 || status == 403)) {
            return new BusinessException(
                    "MODEL_AUTH_FAILED", "智能服务认证失败，请联系管理员", HttpStatus.BAD_GATEWAY);
        }
        if (isQuotaExhausted(error, status)) {
            return new BusinessException(
                    "MODEL_QUOTA_EXHAUSTED", "智能服务额度不足，请联系管理员处理", HttpStatus.SERVICE_UNAVAILABLE);
        }
        if (status != null && status == 429) {
            return new BusinessException(
                    "MODEL_UNAVAILABLE", "智能服务请求过于频繁，请稍后重试", HttpStatus.SERVICE_UNAVAILABLE);
        }
        if (findCause(error, TimeoutException.class) != null
                || findCause(error, SocketTimeoutException.class) != null
                || findCause(error, HttpTimeoutException.class) != null
                || (status != null && (status == 408 || status == 504))) {
            return new BusinessException(
                    "MODEL_UNAVAILABLE", "智能服务响应超时，请稍后重试", HttpStatus.GATEWAY_TIMEOUT);
        }
        if (status != null && status >= 500) {
            return new BusinessException(
                    "MODEL_UNAVAILABLE", "智能服务暂时不可用，请稍后重试", HttpStatus.BAD_GATEWAY);
        }
        if (findCause(error, OpenAIInvalidDataException.class) != null
                || findCause(error, DecodingException.class) != null
                || findCause(error, tools.jackson.core.JacksonException.class) != null
                || findCause(error, com.fasterxml.jackson.core.JsonProcessingException.class) != null) {
            return new BusinessException(
                    "AGENT_OUTPUT_INVALID", "模型返回的数据无法解析，请稍后重试", HttpStatus.BAD_GATEWAY);
        }
        if (findCause(error, OpenAIIoException.class) != null
                || findCause(error, WebClientRequestException.class) != null
                || findCause(error, IOException.class) != null) {
            return new BusinessException(
                    "MODEL_UNAVAILABLE", "智能服务暂时不可用，请稍后重试", HttpStatus.BAD_GATEWAY);
        }
        return new BusinessException(
                "AGENT_EXECUTION_FAILED", "智能回复生成失败，请稍后重试", HttpStatus.INTERNAL_SERVER_ERROR);
    }

    private static boolean isQuotaExhausted(Throwable error, Integer status) {
        if (status == null || (status != 400 && status != 429)) {
            return false;
        }
        OpenAIServiceException sdkError = findCause(error, OpenAIServiceException.class);
        if (sdkError == null) {
            return false;
        }

        // 只检查供应商响应的错误字段，不根据外层异常或请求文本推断额度。
        // 兼容供应商缺失可选字段的响应，避免读取字段时再次抛出 SDK 数据异常。
        JsonField<?> responseBody = sdkError.body();
        Map<String, JsonValue> body = responseBody.asObject().orElseGet(Collections::emptyMap);
        String message = providerField(body, "message").strip().toLowerCase(Locale.ROOT);
        return "insufficient_quota".equals(providerField(body, "code"))
                || "insufficient_quota".equals(providerField(body, "type"))
                || message.equals("you have insufficient credits to make this request")
                || message.startsWith("you have insufficient credits to make this request.");
    }

    private static String providerField(Map<String, JsonValue> body, String field) {
        JsonField<?> value = body.get(field);
        return value == null ? "" : value.asString().orElse("");
    }

    private static Integer providerStatus(Throwable error) {
        // Spring AI 2 的 OpenAI 模型使用 OpenAI Java SDK，而非 WebClient 的异常体系。
        OpenAIServiceException sdkError = findCause(error, OpenAIServiceException.class);
        if (sdkError != null) {
            return sdkError.statusCode();
        }
        WebClientResponseException reactiveError = findCause(error, WebClientResponseException.class);
        if (reactiveError != null) {
            return reactiveError.getStatusCode().value();
        }
        RestClientResponseException blockingError = findCause(error, RestClientResponseException.class);
        return blockingError == null ? null : blockingError.getStatusCode().value();
    }

    private static <T extends Throwable> T findCause(Throwable error, Class<T> type) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable current = error; current != null && visited.add(current); current = current.getCause()) {
            if (type.isInstance(current)) {
                return type.cast(current);
            }
        }
        return null;
    }
}
