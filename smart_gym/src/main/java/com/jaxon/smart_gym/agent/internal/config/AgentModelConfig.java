package com.jaxon.smart_gym.agent.internal.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class AgentModelConfig {

    @Bean
    public ChatClient agentChatClient(ChatClient.Builder builder) {
        return builder.build();
    }
}
