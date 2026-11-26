package com.jaxon.smart_gym.agent.internal.gateway;

import com.jaxon.smart_gym.agent.internal.model.AgentModelChunk;
import com.jaxon.smart_gym.agent.internal.model.AgentPrompt;

import reactor.core.publisher.Flux;

public interface AgentModelGateway {

    Flux<AgentModelChunk> stream(AgentPrompt prompt);

    <T> T generateStructured(
            AgentPrompt prompt, Class<T> responseType);
}
