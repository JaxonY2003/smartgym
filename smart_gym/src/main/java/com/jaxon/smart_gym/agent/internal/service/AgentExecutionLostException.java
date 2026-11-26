package com.jaxon.smart_gym.agent.internal.service;

public class AgentExecutionLostException extends RuntimeException {

    public AgentExecutionLostException(String runId) {
        super("Agent execution lease is no longer valid: " + runId);
    }
}
