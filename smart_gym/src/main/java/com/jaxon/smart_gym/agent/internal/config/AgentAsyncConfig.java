package com.jaxon.smart_gym.agent.internal.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 专用后台线程池
 * AgentAsyncConfig
 */
@Configuration(proxyBeanMethods = false)
public class AgentAsyncConfig {

    @Bean
    public ThreadPoolTaskExecutor agentExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();

        executor.setThreadNamePrefix("agent-run-");
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);

        // 当前阶段不排队，最多同时执行 4 个任务。
        // 达到上限时明确拒绝，避免任务无限堆积。
        executor.setQueueCapacity(0);

        executor.setKeepAliveSeconds(60);
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);

        return executor;
    }
}
