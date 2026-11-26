package com.jaxon.smart_gym.agent.internal.gateway;

import com.jaxon.smart_gym.agent.internal.domain.QaContextRequirement;
import com.jaxon.smart_gym.agent.internal.model.AgentModelChunk;
import com.jaxon.smart_gym.agent.internal.model.AgentPrompt;
import com.jaxon.smart_gym.agent.internal.model.AgentToolExecutionContext;
import com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink;

import reactor.core.publisher.Flux;

public interface AgentQaModelGateway {

    Flux<AgentModelChunk> stream(
            AgentPrompt prompt,
            QaContextRequirement requirement,
            AgentToolExecutionContext executionContext);

    /**
     * 原有模型替身可以继续实现三参数方法。
     * 生产网关覆盖此方法，传递本轮事件回调。
     */
    default Flux<AgentModelChunk> stream(
            AgentPrompt prompt,
            QaContextRequirement requirement,
            AgentToolExecutionContext executionContext,
            AgentRunEventSink events) {

        return stream(
                prompt,
                requirement,
                executionContext);
    }
}
