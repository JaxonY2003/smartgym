package com.jaxon.smart_gym.agent.internal.tool;

import java.util.Map;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.agent.internal.dto.AgentToolCallResponse;
import com.jaxon.smart_gym.agent.internal.model.AgentToolExecutionContext;
import com.jaxon.smart_gym.agent.internal.service.AgentExecutionLostException;
import com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink;
import com.jaxon.smart_gym.agent.internal.service.AgentToolCallService;

@Service
public class RecentWorkoutToolExecutor {

    private static final Logger log = LoggerFactory.getLogger(RecentWorkoutToolExecutor.class);

    private final AgentToolCallService toolCalls;

    private final RecentWorkoutQueryService queryService;

    public RecentWorkoutToolExecutor(
            AgentToolCallService toolCalls,
            RecentWorkoutQueryService queryService) {

        this.toolCalls = toolCalls;
        this.queryService = queryService;
    }

    /**
     * 保留不需要实时事件的调用入口。
     */
    @Transactional(propagation = Propagation.NEVER)
    public RecentWorkoutQueryService.Result query(
            AgentToolExecutionContext context,
            Integer lookbackDays,
            Integer limit) {

        return query(
                context,
                lookbackDays,
                limit,
                AgentRunEventSink.NOOP);
    }

    @Transactional(propagation = Propagation.NEVER)
    public RecentWorkoutQueryService.Result query(
            AgentToolExecutionContext context,
            Integer lookbackDays,
            Integer limit,
            AgentRunEventSink events) {

        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(events, "events");

        int days = lookbackDays == null
                ? RecentWorkoutQueryService.DEFAULT_LOOKBACK_DAYS
                : lookbackDays;

        int size = limit == null
                ? RecentWorkoutQueryService.DEFAULT_LIMIT
                : limit;

        long startedNanos = System.nanoTime();

        /*
         * start 内部检查租约并插入 RUNNING。
         * 方法返回后，开始记录已经提交。
         *
         * 范围校验仍由原查询服务执行。
         * 非法参数也会留下失败调用记录。
         */
        AgentToolCallResponse started = toolCalls.start(
                context,
                RecentWorkoutTools.TOOL_NAME,
                Map.of(
                        "lookbackDays", days,
                        "limit", size,
                        "referenceDateUtc",
                        context.referenceDateUtc().toString(),
                        "queryTimezone", "UTC"));

        events.toolCall(started);

        RecentWorkoutQueryService.Result result;

        try {
            result = Objects.requireNonNull(
                    queryService.query(
                            context.userId(),
                            context.referenceDateUtc(),
                            days,
                            size),
                    "训练记录查询结果不能为空");

        } catch (AgentExecutionLostException lost) {
            // 失租后，旧执行者不能再写入工具状态。
            throw lost;

        } catch (RuntimeException queryError) {
            try {
                AgentToolCallResponse failed = toolCalls.fail(
                        context,
                        started,
                        elapsedMs(startedNanos));

                events.toolCall(failed);

            } catch (AgentExecutionLostException lost) {
                // 优先传播失租，由现有任务机制接管。
                throw lost;

            } catch (RuntimeException recordError) {
                if (recordError != queryError) {
                    queryError.addSuppressed(recordError);
                }

                log.warn(
                        "Unable to persist tool failure, runId={}, toolCallId={}",
                        context.runId(),
                        started.toolCallId());
            }

            // 保留原始业务异常和原有错误转换语义。
            throw queryError;
        }

        String summary = """
                已查询 %s 至 %s（UTC）的已完成训练：共 %d 条，返回 %d 条%s
                """.formatted(
                result.from(),
                result.to(),
                result.total(),
                result.returnedCount(),
                result.truncated()
                        ? "，结果已截断"
                        : "")
                .strip();

        /*
         * succeed 内部再次检查租约。
         * 更新失败时，不把结果返回给模型。
         */
        AgentToolCallResponse succeeded = toolCalls.succeed(
                context,
                started,
                Map.of(
                        "from", result.from().toString(),
                        "to", result.to().toString(),
                        "queryTimezone", result.queryTimezone(),
                        "sessionStatus", result.sessionStatus(),
                        "total", result.total(),
                        "returnedCount", result.returnedCount(),
                        "truncated", result.truncated(),
                        "summary", summary),
                elapsedMs(startedNanos));

        events.toolCall(succeeded);

        return result;
    }

    private int elapsedMs(long startedNanos) {
        long elapsed = (System.nanoTime() - startedNanos) / 1_000_000L;

        return (int) Math.min(
                Integer.MAX_VALUE,
                Math.max(0L, elapsed));
    }
}