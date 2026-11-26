package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;

import java.time.Clock;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

import com.jaxon.smart_gym.agent.internal.config.AgentTaskConfig;
import com.jaxon.smart_gym.common.config.TimeConfig;
import com.jaxon.smart_gym.training.internal.mapper.ExerciseMapper;
import com.jaxon.smart_gym.workout.internal.mapper.*;
import com.jaxon.smart_gym.workout.internal.service.WorkoutService;
import tools.jackson.databind.json.JsonMapper;

/** 同时加载真实生产 Clock 配置，验证默认时钟与 Agent 显式限定符；不连接数据库。 */
class AgentClockConfigurationTests {
    @Test
    void unqualifiedWorkoutServiceUsesPrimaryUtcClock() {
        try (var context = context()) {
            var utcClock = context.getBean("utcClock", Clock.class);
            assertSame(utcClock, context.getBean(Clock.class));
            assertSame(utcClock, ReflectionTestUtils.getField(context.getBean(WorkoutService.class), "clock"));
        }
    }

    @Test
    void qualifiedTaskSnapshotStillUsesAgentTaskClock() {
        try (var context = context()) {
            assertSame(context.getBean("agentTaskClock", Clock.class),
                    ReflectionTestUtils.getField(context.getBean(AgentTaskSnapshotCodec.class), "clock"));
        }
    }

    private AnnotationConfigApplicationContext context() {
        var context = new AnnotationConfigApplicationContext();
        try {
            context.register(TimeConfig.class, AgentTaskConfig.class,
                    WorkoutService.class, AgentTaskSnapshotCodec.class);
            context.registerBean(JsonMapper.class, () -> JsonMapper.builder().build());
            context.registerBean(WorkoutPlanMapper.class, () -> mock(WorkoutPlanMapper.class));
            context.registerBean(WorkoutPlanDayMapper.class, () -> mock(WorkoutPlanDayMapper.class));
            context.registerBean(WorkoutPlanExerciseMapper.class, () -> mock(WorkoutPlanExerciseMapper.class));
            context.registerBean(WorkoutSessionMapper.class, () -> mock(WorkoutSessionMapper.class));
            context.registerBean(WorkoutSetRecordMapper.class, () -> mock(WorkoutSetRecordMapper.class));
            context.registerBean(WorkoutFeedbackMapper.class, () -> mock(WorkoutFeedbackMapper.class));
            context.registerBean(ExerciseMapper.class, () -> mock(ExerciseMapper.class));
            context.refresh();
            return context;
        } catch (RuntimeException | Error error) {
            context.close();
            throw error;
        }
    }
}
