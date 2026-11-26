package com.jaxon.smart_gym.admin.internal.dto.response;

import java.time.OffsetDateTime;

public record AdminRunResponse(String runId, long userId, String intent, String status, String draftType, String confirmationStatus,
        String modelName, Integer inputTokens, Integer outputTokens, Integer durationMs, String errorCode,
        OffsetDateTime createdAt, OffsetDateTime completedAt) {
}
