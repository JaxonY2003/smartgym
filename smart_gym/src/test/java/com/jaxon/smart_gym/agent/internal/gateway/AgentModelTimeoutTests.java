package com.jaxon.smart_gym.agent.internal.gateway;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.http.HttpStatus;

import com.jaxon.smart_gym.agent.internal.model.AgentModelChunk;
import com.jaxon.smart_gym.agent.internal.model.AgentPrompt;
import com.jaxon.smart_gym.common.exception.BusinessException;

import reactor.core.publisher.Flux;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/** Real ChatClient and timeout operators, with a local model and accelerated timers. */
@Isolated("Temporarily replaces Reactor's parallel timer scheduler")
class AgentModelTimeoutTests {
    private static final Duration TEST_WAIT = Duration.ofSeconds(5);
    private Schedulers.Snapshot schedulers;
    private AcceleratedTimers timers;

    @BeforeEach
    void accelerateTimers() {
        // 120 simulated seconds take 1.2 real seconds; no network/model request is made.
        timers = new AcceleratedTimers();
        Scheduler scheduler = Schedulers.fromExecutorService(timers);
        schedulers = Schedulers.setFactoryWithSnapshot(new Schedulers.Factory() {
            @Override
            public Scheduler newParallel(int parallelism, ThreadFactory threadFactory) {
                return scheduler;
            }
        });
    }

    @AfterEach
    void restoreTimers() {
        try {
            Schedulers.resetFrom(schedulers);
        } finally {
            timers.shutdownNow();
        }
    }

    @Test
    void firstContentMayArriveAfterTheOldThirtySecondDeadline() {
        var gateway = gateway(() -> responses("回复").delaySubscription(Duration.ofSeconds(95)));

        assertEquals(List.of(new AgentModelChunk("回复")),
                gateway.stream(prompt()).collectList().block(TEST_WAIT));
    }

    @Test
    void idleDeadlineRestartsAfterEachContentChunk() {
        var gateway = gateway(() -> responses("第一段", "第二段").delayElements(Duration.ofSeconds(95)));

        assertEquals(List.of(new AgentModelChunk("第一段"), new AgentModelChunk("第二段")),
                gateway.stream(prompt()).collectList().block(TEST_WAIT));
    }

    @Test
    void completeStructuredJsonMayTakeLongerThanThirtySeconds() {
        var gateway = gateway(() -> responses("{", "\"value\"", ":", "\"", "o", "k", "\"", "}")
                .delayElements(Duration.ofSeconds(12)));

        assertEquals(new Result("ok"), gateway.generateStructured(prompt(), Result.class));
    }

    @Test
    void streamWithoutContentStillTimesOutAndCancelsTheModel() {
        var cancelled = new AtomicBoolean();
        var gateway = gateway(() -> Flux.<ChatResponse>never().doOnCancel(() -> cancelled.set(true)));

        BusinessException error = assertThrows(BusinessException.class,
                () -> gateway.stream(prompt()).collectList().block(TEST_WAIT));

        assertTimeoutError(error);
        assertTrue(cancelled.get(), "The expired model subscription must be cancelled");
    }

    @Test
    void structuredTotalDeadlineIsEnforcedEvenWhileContentKeepsArriving() {
        var cancelled = new AtomicBoolean();
        var gateway = gateway(() -> Flux.concat(responses("{\"value\":\""),
                        Flux.interval(Duration.ofSeconds(10)).map(ignored -> response("x")))
                .doOnCancel(() -> cancelled.set(true)));

        BusinessException error = assertThrows(BusinessException.class,
                () -> gateway.generateStructured(prompt(), Result.class));

        assertTimeoutError(error);
        assertTrue(cancelled.get(), "The unfinished JSON stream must be cancelled");
    }

    private static void assertTimeoutError(BusinessException error) {
        assertEquals("MODEL_UNAVAILABLE", error.getCode());
        assertEquals(HttpStatus.GATEWAY_TIMEOUT, error.getStatus());
        assertEquals("智能服务响应超时，请稍后重试", error.getMessage());
    }

    private static SpringAiAgentModelGateway gateway(Supplier<Flux<ChatResponse>> responses) {
        ChatModel model = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                throw new AssertionError("Only the local streaming model should be used");
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return responses.get();
            }
        };
        return new SpringAiAgentModelGateway(ChatClient.create(model));
    }

    private static AgentPrompt prompt() {
        return new AgentPrompt("测试系统提示", "测试问题", List.of(), null);
    }

    private static Flux<ChatResponse> responses(String... chunks) {
        return Flux.fromArray(chunks).map(AgentModelTimeoutTests::response);
    }

    private static ChatResponse response(String content) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(content))));
    }

    public record Result(String value) { }

    private static final class AcceleratedTimers extends ScheduledThreadPoolExecutor {
        AcceleratedTimers() {
            super(2);
            setRemoveOnCancelPolicy(true);
        }

        private long accelerated(long delay, TimeUnit unit) {
            return unit.toNanos(delay) / 100;
        }

        @Override
        public ScheduledFuture<?> schedule(Runnable task, long delay, TimeUnit unit) {
            return super.schedule(task, accelerated(delay, unit), TimeUnit.NANOSECONDS);
        }

        @Override
        public <V> ScheduledFuture<V> schedule(Callable<V> task, long delay, TimeUnit unit) {
            return super.schedule(task, accelerated(delay, unit), TimeUnit.NANOSECONDS);
        }

        @Override
        public ScheduledFuture<?> scheduleAtFixedRate(Runnable task, long delay, long period, TimeUnit unit) {
            return super.scheduleAtFixedRate(task, accelerated(delay, unit), accelerated(period, unit), TimeUnit.NANOSECONDS);
        }

        @Override
        public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, long delay, long period, TimeUnit unit) {
            return super.scheduleWithFixedDelay(task, accelerated(delay, unit), accelerated(period, unit), TimeUnit.NANOSECONDS);
        }
    }
}
