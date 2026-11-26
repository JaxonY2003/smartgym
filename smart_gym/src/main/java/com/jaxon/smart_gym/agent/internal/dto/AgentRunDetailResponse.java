package com.jaxon.smart_gym.agent.internal.dto;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import com.jaxon.smart_gym.agent.internal.domain.AgentConfirmationStatus;
import com.jaxon.smart_gym.agent.internal.domain.AgentDraftType;
import com.jaxon.smart_gym.agent.internal.domain.AgentIntent;
import com.jaxon.smart_gym.agent.internal.domain.AgentRunStatus;

public record AgentRunDetailResponse(
        String runId,
        String conversationId,
        AgentRunStatus status,
        AgentIntent intent,
        List<AgentStepResponse> steps,
        AgentDraftType draftType,
        Map<String, Object> draft,
        OffsetDateTime createdAt,
        OffsetDateTime completedAt,
        String errorCode,
        String errorMessage,
        AgentConfirmationStatus confirmationStatus,
        OffsetDateTime draftExpiresAt,
        List<AgentToolCallResponse> toolCalls,
        List<KnowledgeSourceRef> sources) {

    public AgentRunDetailResponse {
        toolCalls = toolCalls == null
                ? List.of()
                : List.copyOf(toolCalls);
        sources = sources == null ? List.of() : List.copyOf(sources);
    }
}