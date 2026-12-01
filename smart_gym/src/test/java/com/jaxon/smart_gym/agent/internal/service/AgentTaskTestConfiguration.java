package com.jaxon.smart_gym.agent.internal.service;

import java.time.Clock;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/** 复用真实任务服务与事务代理；扫描器由测试显式触发，避免定时扫描抢走测试夹具。 */
@TestConfiguration(proxyBeanMethods = false)
@Import({AgentTaskSnapshotCodec.class, AgentTaskService.class,
        AgentExecutionGuard.class, AgentTaskRunner.class, AgentToolCallService.class, WorkoutTaskStateStore.class, KnowledgeRetriever.class})
class AgentTaskTestConfiguration {
    @Bean MealRecordPreviewService mealRecordPreviewService() {
        return org.mockito.Mockito.mock(MealRecordPreviewService.class);
    }

    @Bean AgentMealPlanDraftService agentMealPlanDraftService() {
        return org.mockito.Mockito.mock(AgentMealPlanDraftService.class);
    }

    @Bean WorkoutAdjustmentService workoutAdjustmentService() {
        return org.mockito.Mockito.mock(WorkoutAdjustmentService.class);
    }

    @Bean WorkoutPlanRevisionService workoutPlanRevisionService() {
        return org.mockito.Mockito.mock(WorkoutPlanRevisionService.class);
    }

    @Bean WorkoutRevisionResolver workoutRevisionResolver() {
        return org.mockito.Mockito.mock(WorkoutRevisionResolver.class);
    }

    @Bean Clock agentTaskClock() { return Clock.systemUTC(); }

    @Bean(destroyMethod = "shutdownNow")
    ScheduledExecutorService agentLeaseTimer() {
        var timer = new ScheduledThreadPoolExecutor(1, runnable -> {
            var thread = new Thread(runnable, "agent-test-heartbeat");
            thread.setDaemon(true);
            return thread;
        });
        timer.setRemoveOnCancelPolicy(true);
        return timer;
    }
}
