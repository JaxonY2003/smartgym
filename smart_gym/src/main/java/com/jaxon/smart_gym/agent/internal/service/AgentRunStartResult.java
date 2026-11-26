package com.jaxon.smart_gym.agent.internal.service;

import com.jaxon.smart_gym.agent.internal.entity.AgentRun;

public record AgentRunStartResult(
        AgentRun run,
        boolean created) {
    public static AgentRunStartResult created(AgentRun run) {
        return new AgentRunStartResult(run, true);
    }

    public static AgentRunStartResult reused(AgentRun run) {
        return new AgentRunStartResult(run, false);
    }
}
