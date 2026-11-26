package com.jaxon.smart_gym.agent.internal.dto;

import java.util.List;
import java.util.Objects;

import com.jaxon.smart_gym.agent.internal.domain.AgentDraftType;
import com.jaxon.smart_gym.agent.internal.domain.AgentRunStatus;

public record ConfirmRunResponse(
        String runId,
        AgentRunStatus status,
        List<CreatedResource> createdResources

) {
    public ConfirmRunResponse {
        createdResources = List.copyOf(
                Objects.requireNonNull(
                        createdResources,
                        "createdResources 不能为空"));
    }

    public record CreatedResource(
            AgentDraftType type,
            Long id) {
    }
}
