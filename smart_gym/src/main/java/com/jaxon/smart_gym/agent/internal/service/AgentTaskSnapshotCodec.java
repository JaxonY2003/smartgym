package com.jaxon.smart_gym.agent.internal.service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.jaxon.smart_gym.agent.internal.dto.SendMessageRequest;
import com.jaxon.smart_gym.common.exception.BusinessException;

import tools.jackson.databind.json.JsonMapper;

@Component
public class AgentTaskSnapshotCodec {

    private static final int CURRENT_VERSION = 1;

    private final JsonMapper jsonMapper;
    private final Clock clock;

    public AgentTaskSnapshotCodec(
            JsonMapper jsonMapper,
            @Qualifier("agentTaskClock") Clock clock) {
        this.jsonMapper = jsonMapper;
        this.clock = clock;
    }

    public record Snapshot(
            int version,
            SendMessageRequest original,
            String effectiveDate,
            String effectiveTimezone) {
    }

    public String encode(SendMessageRequest request) {
        SendMessageRequest.MessageContext context = request.context();

        String date = context == null
                ? LocalDate.now(clock).toString()
                : context.date();

        String timezone = context == null
                ? "UTC"
                : context.timezone();

        // 这里与现有 context 语义保持一致：
        // 没传 context 时采用接收请求当时的 UTC 日期。
        LocalDate.parse(date);
        ZoneId.of(timezone);

        return jsonMapper.writeValueAsString(
                new Snapshot(CURRENT_VERSION, request, date, timezone));
    }

    public SendMessageRequest restore(String requestJson) {
        try {
            Snapshot snapshot = jsonMapper.readValue(
                    requestJson,
                    Snapshot.class);

            if (snapshot.version() != CURRENT_VERSION
                    || snapshot.original() == null
                    || snapshot.effectiveDate == null
                    || snapshot.effectiveTimezone == null) {
                throw new IllegalArgumentException(
                        "Unsupported or incomplete task snapshot");
            }

            SendMessageRequest original = snapshot.original();

            if (original.content() == null
                    || original.content().isBlank()
                    || original.content().length() > 10000
                    || original.clientMessageId() == null
                    || original.clientMessageId().isBlank()
                    || original.clientMessageId().length() > 128) {
                throw new IllegalArgumentException(
                        "Invalid original request");
            }

            LocalDate.parse(snapshot.effectiveDate());
            ZoneId.of(snapshot.effectiveTimezone());

            SendMessageRequest.MessageContext originalContext = original.context();

            if (originalContext != null
                    && (!Objects.equals(
                            originalContext.date(),
                            snapshot.effectiveDate())
                            || !Objects.equals(
                                    originalContext.timezone(),
                                    snapshot.effectiveTimezone()))) {
                throw new IllegalArgumentException(
                        "Task snapshot context mismatch");
            }

            return new SendMessageRequest(
                    original.content(),
                    original.clientMessageId(),
                    new SendMessageRequest.MessageContext(
                            snapshot.effectiveDate(),
                            snapshot.effectiveTimezone(),
                            originalContext == null
                                    ? null
                                    : originalContext.workoutAdjustment(),
                            originalContext == null
                                    ? null
                                    : originalContext.workoutRevision()));
        } catch (RuntimeException error) {
            BusinessException response = new BusinessException(
                    "AGENT_TASK_PAYLOAD_INVALID",
                    "任务请求快照无法恢复",
                    HttpStatus.INTERNAL_SERVER_ERROR);

            response.initCause(error);
            throw response;
        }
    }
}
