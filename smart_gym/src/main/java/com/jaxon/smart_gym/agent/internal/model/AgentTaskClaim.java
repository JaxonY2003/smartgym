package com.jaxon.smart_gym.agent.internal.model;

import com.jaxon.smart_gym.agent.internal.entity.AgentRun;

public record AgentTaskClaim(
        AgentRun run,
        AgentExecutionLease lease,
        String requestJson,
        String traceId) {
}
