package com.jaxon.smart_gym.agent.internal.service;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.agent.internal.dto.AgentRunExecutionResponse;
import com.jaxon.smart_gym.agent.internal.model.AgentTaskClaim;
import com.jaxon.smart_gym.agent.internal.model.AgentTaskExecution;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.trace.TraceIdUtils;

@Service
public class AgentTaskRunner {
    private static final Logger log = LoggerFactory.getLogger(AgentTaskRunner.class);

    private final AgentTaskService tasks;
    private final AgentTaskSnapshotCodec snapshots;
    private final AgentRunTransactionService transactions;
    private final ScheduledExecutorService leaseTimer;

    public AgentTaskRunner(
            AgentTaskService tasks,
            AgentTaskSnapshotCodec snapshots,
            AgentRunTransactionService transactions,
            @Qualifier("agentLeaseTimer") ScheduledExecutorService leaseTimer) {

        this.tasks = tasks;
        this.snapshots = snapshots;
        this.transactions = transactions;
        this.leaseTimer = leaseTimer;
    }

    private void renew(AgentTaskClaim claim) {
        try {
            tasks.heartbeat(claim.lease());

        } catch (RuntimeException error) {
            // 临时数据库异常不在心跳线程里直接改 Run 状态。
            // 如果持续无法续租，过期扫描器会处理。
            log.warn(
                    "Agent heartbeat failed, runId={}",
                    claim.lease().runId(),
                    error);
        }
    }

    @Transactional(propagation = Propagation.NEVER)
    public AgentRunExecutionResponse run(
            String runId,
            Function<AgentTaskExecution, AgentRunExecutionResponse> body) {

        AgentTaskClaim claim = tasks.tryClaim(runId);

        if (claim == null) {
            // 已被其他执行者认领，或者已经结束。
            return null;
        }

        String previousTraceId = MDC.get(TraceIdUtils.MDC_KEY);

        if (claim.traceId() == null) {
            MDC.remove(TraceIdUtils.MDC_KEY);
        } else {
            MDC.put(
                    TraceIdUtils.MDC_KEY,
                    claim.traceId());
        }

        ScheduledFuture<?> heartbeat = null;

        try {
            heartbeat = leaseTimer.scheduleWithFixedDelay(
                    () -> renew(claim),
                    10,
                    10,
                    TimeUnit.SECONDS);

            AgentTaskExecution execution = new AgentTaskExecution(
                    claim.run(),
                    claim.lease(),
                    snapshots.restore(
                            claim.requestJson()));

            // 此时认领事务已经提交，模型执行不持有数据库事务。
            return body.apply(execution);

        } catch (AgentExecutionLostException lost) {
            // 自己已经没有写入资格，不能再尝试修改 Run。
            throw lost;

        } catch (RuntimeException error) {
            persistDriverFailure(claim, error);
            throw error;

        } finally {
            if (heartbeat != null) {
                heartbeat.cancel(false);
            }

            if (previousTraceId == null) {
                MDC.remove(TraceIdUtils.MDC_KEY);
            } else {
                MDC.put(
                        TraceIdUtils.MDC_KEY,
                        previousTraceId);
            }
        }
    }

    private void persistDriverFailure(
            AgentTaskClaim claim,
            RuntimeException error) {

        String code = "AGENT_EXECUTION_FAILED";
        String message = "Agent 执行失败，请重新发起请求";

        if (error instanceof BusinessException business) {
            code = business.getCode();
            message = business.getMessage();
        }

        boolean interrupted = Thread.interrupted();

        try {
            transactions.fail(
                    claim.lease().userId(),
                    claim.lease().runId(),
                    "EXECUTION_DRIVER",
                    code,
                    message,
                    0,
                    claim.lease().token());

        } catch (AgentExecutionLostException ignored) {
            // 编排器可能已经成功保存失败终态，
            // 或者租约已经失效。两种情况都不能再次追加失败记录。

        } catch (RuntimeException persistenceError) {
            log.error(
                    "Failed to persist task driver failure, runId={}",
                    claim.lease().runId(),
                    persistenceError);

        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }

    }
}
