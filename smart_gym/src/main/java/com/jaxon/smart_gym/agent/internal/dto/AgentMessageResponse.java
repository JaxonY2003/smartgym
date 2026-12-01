package com.jaxon.smart_gym.agent.internal.dto;

import java.time.OffsetDateTime;

public record AgentMessageResponse(
        String id,
        String conversationId,
        String runId,
        Integer sequenceNo,
        String role,
        String content,
        OffsetDateTime createdAt,
        AgentFeedbackResponse feedback) {

}
