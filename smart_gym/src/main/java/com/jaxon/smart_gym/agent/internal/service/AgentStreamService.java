package com.jaxon.smart_gym.agent.internal.service;

import java.io.IOException;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.jaxon.smart_gym.agent.internal.domain.AgentRunStatus;
import com.jaxon.smart_gym.agent.internal.dto.AgentRunExecutionResponse;
import com.jaxon.smart_gym.agent.internal.dto.SendMessageRequest;
import com.jaxon.smart_gym.agent.internal.entity.AgentRun;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.trace.TraceIdUtils;

/**
 * 负责请求线程与后台线程的衔接，同时将连接异常限制在事件输出层。
 * AgentStreamService
 */
@Service
public class AgentStreamService {

    private static final Logger log = LoggerFactory.getLogger(AgentStreamService.class);

    // Intent, requirements and draft generation may each take two minutes, plus
    // local processing.
    private static final long STREAM_TIMEOUT_MS = 420_000L;

    private final AgentRunTransactionService transactionService;
    private final AgentTaskDispatcher dispatcher;

    public AgentStreamService(
            AgentRunTransactionService transactionService,
            AgentTaskDispatcher dispatcher) {

        this.transactionService = transactionService;
        this.dispatcher = dispatcher;
    }

    @Transactional(propagation = Propagation.NEVER)
    public SseEmitter open(
            Long userId,
            String conversationId,
            SendMessageRequest request,
            String traceId) {

        AgentRunStartResult result = transactionService.start(userId, conversationId, request);

        AgentRun run = result.run();

        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT_MS);

        SseEventSink events = new SseEventSink(emitter, run.getId());

        if (!result.created()) {
            events.send(
                    "run_reused",
                    new AgentRunEventSink.RunReused(
                            run.getId(),
                            AgentRunStatus.valueOf(run.getStatus())));

            events.complete();

            return emitter;
        }

        /*
         * 尽早返回 runId。
         * 即使后台任务仍在排队，前端也能通过 GET 查询。
         */
        events.send(
                "status",
                new AgentRunEventSink.Status(
                        run.getId(),
                        "accepted",
                        "消息已接收"));

        boolean submitted = dispatcher.submit(userId, run.getId(), events, events::complete);

        if (!submitted) {
            // 数据库任务已经接收成功。
            // 当前没有即时执行容量，后续由扫描器处理。
            events.send(
                    "run_reused",
                    new AgentRunEventSink.RunReused(
                            run.getId(),
                            AgentRunStatus.RUNNING));

            events.complete();
        }

        return emitter;
    }


    private void validateContext(SendMessageRequest request) {
        SendMessageRequest.MessageContext context = request.context();

        if (context == null) {
            return;
        }

        if (context.date() == null || context.timezone() == null) {
            throw invalidContext();
        }

        try {
            LocalDate.parse(context.date());
            ZoneId.of(context.timezone());
        } catch (DateTimeException exception) {
            throw invalidContext();
        }
    }

    private BusinessException invalidContext() {
        return new BusinessException(
                "VALIDATION_ERROR",
                "context.date 或 context.timezone 格式不正确",
                HttpStatus.UNPROCESSABLE_ENTITY);
    }

    /**
     * 只管理事件输出，不改变 Run 的业务状态。
     */
    static final class SseEventSink
            implements AgentRunEventSink {

        private final SseEmitter emitter;
        private final String runId;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        SseEventSink(
                SseEmitter emitter,
                String runId) {
            this.emitter = emitter;
            this.runId = runId;

            emitter.onCompletion(() -> closed.set(true));
            emitter.onError(error -> closed.set(true));
            emitter.onTimeout(this::complete);
        }

        @Override
        public void send(String eventName, Object data) {
            if (closed.get()) {
                return;
            }

            try {
                emitter.send(
                        SseEmitter.event()
                                .name(eventName)
                                .data(data, MediaType.APPLICATION_JSON));

            } catch (IOException exception) {
                // 连接写入失败交给容器处理，后台业务继续。
                closed.set(true);

                log.debug(
                        "Agent SSE connection closed, runId={}",
                        runId,
                        exception);

            } catch (RuntimeException exception) {
                // 事件输出失败不进入 Agent 的业务失败分支。
                closed.set(true);

                log.warn(
                        "Agent SSE delivery failed, runId={}",
                        runId,
                        exception);

                try {
                    emitter.completeWithError(exception);
                } catch (RuntimeException ignored) {
                    // 连接可能已经被容器关闭。
                }
            }
        }

        private void complete() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }

            try {
                emitter.complete();
            } catch (RuntimeException exception) {
                log.debug(
                        "Agent SSE already completed, runId={}",
                        runId,
                        exception);
            }
        }
    }
}