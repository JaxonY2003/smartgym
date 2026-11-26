package com.jaxon.smart_gym.agent.internal.model;

import com.jaxon.smart_gym.agent.internal.dto.SendMessageRequest;
import com.jaxon.smart_gym.agent.internal.entity.AgentRun;

public record AgentTaskExecution(
        AgentRun run,
        AgentExecutionLease lease,
        SendMessageRequest request) {

}
