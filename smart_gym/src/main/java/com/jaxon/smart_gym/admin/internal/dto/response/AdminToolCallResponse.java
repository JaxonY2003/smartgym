package com.jaxon.smart_gym.admin.internal.dto.response;

import java.time.OffsetDateTime;

public record AdminToolCallResponse(String runId, String toolCallId, String toolName, String status, Integer durationMs, OffsetDateTime createdAt) {
}
