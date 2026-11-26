package com.jaxon.smart_gym.agent.internal.dto;

public record AgentToolCallResponse(
        String runId,
        String toolCallId,
        String tool,
        String status,
        Long durationMs,
        String summary) {

}
