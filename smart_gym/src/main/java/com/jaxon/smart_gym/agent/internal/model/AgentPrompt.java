package com.jaxon.smart_gym.agent.internal.model;

import java.util.List;

import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;

public record AgentPrompt(
        String systemPrompt,
        String userMessage,
        List<AgentChatMessage> history,
        HealthCoachContext context) {

}
