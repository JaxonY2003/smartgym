package com.jaxon.smart_gym.agent.internal.tool;

import java.util.Map;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.agent.internal.context.FitnessProfileQueryService;
import com.jaxon.smart_gym.agent.internal.context.FitnessProfileSnapshot;
import com.jaxon.smart_gym.agent.internal.dto.AgentToolCallResponse;
import com.jaxon.smart_gym.agent.internal.model.AgentToolExecutionContext;
import com.jaxon.smart_gym.agent.internal.service.AgentExecutionLostException;
import com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink;
import com.jaxon.smart_gym.agent.internal.service.AgentToolCallService;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class FitnessProfileToolExecutor {

    private static final Logger log = LoggerFactory.getLogger(
            FitnessProfileToolExecutor.class);

    private final AgentToolCallService toolCalls;

    private final FitnessProfileQueryService queryService;

    @Transactional(propagation = Propagation.NEVER)
    public FitnessProfileSnapshot query(
            AgentToolExecutionContext context) {

        return query(
                context,
                AgentRunEventSink.NOOP);
    }

    @Transactional(propagation = Propagation.NEVER)
    public FitnessProfileSnapshot query(
            AgentToolExecutionContext context,
            AgentRunEventSink events) {

        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(events, "events");

        long startedNanos = System.nanoTime();

        /*
         * start 内部检查当前任务租约，
         * 并使用独立短事务提交 RUNNING 记录。
         */
        AgentToolCallResponse started = toolCalls.start(
                context,
                AgentToolCatalog.FITNESS_PROFILE,
                Map.of(
                        "referenceDateUtc",
                        context.referenceDateUtc().toString(),
                        "queryTimezone",
                        "UTC"));

        events.toolCall(started);

        FitnessProfileSnapshot result;

        try {
            result = Objects.requireNonNull(
                    queryService.query(
                            context.userId(),
                            context.referenceDateUtc()),
                    "档案查询结果不能为空");

        } catch (AgentExecutionLostException lost) {
            /*
             * 旧执行者失去租约后，
             * 不再尝试写入工具状态。
             */
            throw lost;

        } catch (RuntimeException queryError) {
            try {
                AgentToolCallResponse failed = toolCalls.fail(
                        context,
                        started,
                        elapsedMs(startedNanos));

                events.toolCall(failed);

            } catch (AgentExecutionLostException lost) {
                /*
                 * 失败落库时发现失租，
                 * 优先交给现有任务恢复机制处理。
                 */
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

            throw queryError;
        }

        /*
         * 调用记录只保存固定安全摘要。
         * 体重、限制、器械详情不写入 response_json。
         */
        String summary = result.profileAvailable()
                ? "已读取健康档案与训练目标"
                : "已读取可用个人资料，基础档案尚未建立";

        /*
         * succeed 内部再次校验任务租约。
         * 只有成功记录提交后，才把资料返回给模型。
         */
        AgentToolCallResponse succeeded = toolCalls.succeed(
                context,
                started,
                Map.of(
                        "profileAvailable",
                        result.profileAvailable(),
                        "summary",
                        summary),
                elapsedMs(startedNanos));

        events.toolCall(succeeded);

        return result;
    }

    private int elapsedMs(
            long startedNanos) {

        long elapsed = (System.nanoTime() - startedNanos)
                / 1_000_000L;

        return (int) Math.min(
                Integer.MAX_VALUE,
                Math.max(0L, elapsed));
    }

}
