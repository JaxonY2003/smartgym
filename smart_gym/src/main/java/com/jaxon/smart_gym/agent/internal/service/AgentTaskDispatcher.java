package com.jaxon.smart_gym.agent.internal.service;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

@Service
public class AgentTaskDispatcher {

    private static final Logger log = LoggerFactory.getLogger(AgentTaskDispatcher.class);

    private final AgentTaskService tasks;
    private final AgentTaskWorker worker;
    private final ThreadPoolTaskExecutor executor;

    private final Set<String> localInFlight = ConcurrentHashMap.newKeySet();

    public AgentTaskDispatcher(
            AgentTaskService tasks,
            AgentTaskWorker worker,
            @Qualifier("agentExecutor") ThreadPoolTaskExecutor executor) {

        this.tasks = tasks;
        this.worker = worker;
        this.executor = executor;
    }

    public boolean submit(
            Long userId,
            String runId,
            AgentRunEventSink events,
            Runnable closeEvents) {

        if (!localInFlight.add(runId)) {
            return false;
        }

        try {
            executor.execute(() -> {
                try {
                    worker.execute(userId, runId, events, closeEvents);
                } finally {
                    localInFlight.remove(runId);
                }
            });
            return true;
        } catch (TaskRejectedException rejected) {
            localInFlight.remove(runId);
            return false;
        } catch (RuntimeException error) {
            localInFlight.remove(runId);
            throw error;
        }
    }

    @Scheduled(fixedDelay = 1000, initialDelay = 1000)
    public void dispatchReady() {
        try {
            for (var task : tasks.ready(16)) {
                if (localInFlight.contains(task.getRunId())) {
                    continue;
                }

                boolean accepted = submit(
                        task.getUserId(),
                        task.getRunId(),
                        AgentRunEventSink.NOOP,
                        () -> {
                        });

                if (!accepted) {
                    // 当前线程池没有容量，下次扫描再处理。
                    break;
                }
            }
        } catch (RuntimeException error) {
            log.error(
                    "Agent task dispatch scan failed",
                    error);
        }
    }

    @Scheduled(fixedDelay = 5000, initialDelay = 5000)
    public void expireLostExecutions() {
        try {
            for (String runId : tasks.expired(32)) {
                try {
                    tasks.expire(runId);
                } catch (RuntimeException error) {
                    log.error(
                            "Unable to expire Agent task, runId={}",
                            runId,
                            error);
                }
            }
        } catch (RuntimeException error) {
            log.error(
                    "Agent task expiration scan failed",
                    error);
        }
    }

}
