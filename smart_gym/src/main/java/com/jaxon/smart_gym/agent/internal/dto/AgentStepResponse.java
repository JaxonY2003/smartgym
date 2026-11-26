package com.jaxon.smart_gym.agent.internal.dto;

import java.time.OffsetDateTime;

public record AgentStepResponse(
        String node,
        String status,
        OffsetDateTime startedAt,
        Long durationMs) {

}
