package com.jaxon.smart_gym.agent.internal.service;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HexFormat;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.jaxon.smart_gym.agent.internal.dto.SendMessageRequest;
import com.jaxon.smart_gym.common.exception.BusinessException;

import lombok.RequiredArgsConstructor;
import tools.jackson.databind.json.JsonMapper;

@Component
@RequiredArgsConstructor
public class AgentMessageRequestFingerprint {

    private final JsonMapper jsonMapper;

    public String hash(SendMessageRequest request) {
        validate(request);

        SendMessageRequest.MessageContext context = request.context();

        String date = context == null ? null : context.date();
        String timezone = context == null ? null : context.timezone();

        var adjustment = context == null ? null : context.workoutAdjustment();

        String[] fields = adjustment == null
                ? new String[] {
                        "agent-message-v1", request.content(), date, timezone
                }
                : new String[] {
                        "agent-message-workout-adjustment-v1",
                        request.content(), date, timezone,
                        adjustment.sessionId().toString(),
                        adjustment.feedbackId().toString()
                };

        byte[] canonicalRequest = jsonMapper.writeValueAsBytes(fields);

        try {
            byte[] digest = MessageDigest
                    .getInstance("SHA-256")
                    .digest(canonicalRequest);

            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(
                    "当前运行环境不支持 SHA-256",
                    exception);
        }
    }

    private void validate(SendMessageRequest request) {
        /*
         * Controller 已有 Bean Validation。
         * 这里再检查，是为了保护同步入口和直接调用 Service 的场景。
         */
        if (request == null
                || request.content() == null
                || request.content().isBlank()
                || request.content().length() > 10_000
                || request.clientMessageId() == null
                || request.clientMessageId().isBlank()
                || request.clientMessageId().length() > 128) {
            throw invalidRequest("消息正文或 clientMessageId 不合法");
        }

        SendMessageRequest.MessageContext context = request.context();

        if (context == null) {
            return;
        }

        var adjustment = context.workoutAdjustment();

        if (adjustment != null
                && (adjustment.sessionId() == null || adjustment.sessionId() <= 0
                        || adjustment.feedbackId() == null || adjustment.feedbackId() <= 0)) {
            throw invalidRequest("训练记录 ID 和反馈 ID 必须大于 0");
        }

        if (context.date() == null
                || context.date().isBlank()
                || context.timezone() == null
                || context.timezone().isBlank()) {
            throw invalidRequest("context.date 和 context.timezone 必须同时提供");
        }

        try {
            LocalDate.parse(context.date());
            ZoneId.of(context.timezone());
        } catch (DateTimeException exception) {
            throw invalidRequest(
                    "context.date 或 context.timezone 格式不正确");
        }
    }

    private BusinessException invalidRequest(String message) {
        return new BusinessException(
                "VALIDATION_ERROR",
                message,
                HttpStatus.UNPROCESSABLE_CONTENT);
    }

}
