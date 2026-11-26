package com.jaxon.smart_gym.agent.internal.config;

import java.time.Clock;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class AgentTaskConfig {

    @Bean
    public Clock agentTaskClock() {
        return Clock.systemUTC();
    }

    @Bean(destroyMethod = "shutdownNow")
    public ScheduledExecutorService agentLeaseTimer() {
        AtomicInteger sequence = new AtomicInteger();

        ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(
                2,
                runnable -> {
                    Thread thread = new Thread(
                            runnable,
                            "agent-lease-"
                                    + sequence.incrementAndGet());

                    thread.setDaemon(true);
                    return thread;
                });

        timer.setRemoveOnCancelPolicy(true);

        return timer;
    }
}
