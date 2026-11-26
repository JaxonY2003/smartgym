package com.jaxon.smart_gym.agent.internal.dto;

import com.jaxon.smart_gym.agent.internal.domain.AgentRunStatus;

public record AgentRunExecutionResponse(
        String runId,
        String conversationId,
        String assistantMessageId,
        AgentRunStatus status,
        String content,
        AgentRunDetailResponse detail) {

}
