package com.jaxon.smart_gym.agent.internal.model;

/** Identifies one published intent classifier system prompt. */
public record AgentIntentPromptVersion(Long id, String version, String contentSha256) {
}
