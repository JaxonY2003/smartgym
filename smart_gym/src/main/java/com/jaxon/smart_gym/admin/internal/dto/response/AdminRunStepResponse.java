package com.jaxon.smart_gym.admin.internal.dto.response;

import java.time.OffsetDateTime;

public record AdminRunStepResponse(int stepNo, String node, String status, Integer durationMs, OffsetDateTime startedAt) {
}
