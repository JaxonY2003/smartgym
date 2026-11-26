package com.jaxon.smart_gym.agent.internal.service;

import java.util.List;
import java.util.UUID;

import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.agent.internal.domain.AgentRunStatus;
import com.jaxon.smart_gym.agent.internal.domain.AgentStepStatus;
import com.jaxon.smart_gym.agent.internal.dto.SendMessageRequest;
import com.jaxon.smart_gym.agent.internal.entity.AgentRun;
import com.jaxon.smart_gym.agent.internal.entity.AgentRunTask;
import com.jaxon.smart_gym.agent.internal.mapper.AgentRunMapper;
import com.jaxon.smart_gym.agent.internal.mapper.AgentRunTaskMapper;
import com.jaxon.smart_gym.agent.internal.mapper.AgentToolCallMapper;
import com.jaxon.smart_gym.agent.internal.model.AgentExecutionLease;
import com.jaxon.smart_gym.agent.internal.model.AgentTaskClaim;
import com.jaxon.smart_gym.common.trace.TraceIdUtils;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class AgentTaskService {

    private static final int LEASE_SECONDS = 60;

    private final AgentRunTaskMapper taskMapper;
    private final AgentRunMapper runMapper;
    private final AgentRunService runService;
    private final AgentTaskSnapshotCodec snapshots;
    private final AgentToolCallMapper toolCallMapper;

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(
            AgentRun run,
            SendMessageRequest request) {

        String traceId = MDC.get(TraceIdUtils.MDC_KEY);

        if (traceId != null && traceId.length() > 128) {
            traceId = traceId.substring(0, 128);
        }

        int inserted = taskMapper.insertReady(
                run.getId(),
                run.getUserId(),
                snapshots.encode(request),
                traceId);

        if (inserted != 1) {
            throw new IllegalStateException(
                    "Agent task was not inserted");
        }
    }

    @Transactional(timeout = 10)
    public AgentTaskClaim tryClaim(String runId) {
        String token = UUID.randomUUID().toString();

        int changed = taskMapper.claim(
                runId,
                token,
                LEASE_SECONDS);

        if (changed == 0) {
            return null;
        }

        AgentRunTask task = taskMapper.selectById(runId);

        AgentRun run = runMapper.selectOwnedForUpdate(task.getUserId(), runId);

        if (run == null) {
            throw new IllegalStateException(
                    "Task owner and Run owner do not match");
        }

        AgentRunStatus status = AgentRunStatus.valueOf(run.getStatus());

        if (status != AgentRunStatus.RUNNING) {

            toolCallMapper.interruptRunningOwned(
                    task.getUserId(),
                    runId);
            // 防御性对齐：业务已经结束，不再执行模型。
            finishLockedTask(
                    task,
                    status == AgentRunStatus.FAILED
                            ? "FAILED"
                            : "SUCCEEDED");

            return null;
        }

        return new AgentTaskClaim(
                run,
                new AgentExecutionLease(
                        task.getUserId(),
                        runId,
                        token),
                task.getRequestJson(),
                task.getTraceId());
    }

    @Transactional(timeout = 5)
    public boolean heartbeat(AgentExecutionLease lease) {
        return taskMapper.heartbeat(
                lease.runId(),
                lease.userId(),
                lease.token(),
                LEASE_SECONDS) == 1;
    }

    @Transactional(readOnly = true)
    public List<AgentRunTask> ready(int limit) {
        return taskMapper.selectReady(limit);
    }

    @Transactional(readOnly = true)
    public List<String> expired(int limit) {
        return taskMapper.selectExpired(limit);
    }

    @Transactional(timeout = 10)
    public boolean expire(String runId) {
        AgentRunTask task = taskMapper.selectForUpdate(runId);

        if (task == null
                || !"RUNNING".equals(task.getState())
                || task.getLeaseUntil() == null) {
            return false;
        }

        // 取到行锁后，再取一次数据库时间。
        // 扫描结果可能已经过时，不能直接按扫描结果结束任务。
        if (task.getLeaseUntil().isAfter(
                taskMapper.databaseNow())) {
            return false;
        }

        AgentRun run = runMapper.selectOwnedForUpdate(
                task.getUserId(),
                runId);

        if (run == null) {
            throw new IllegalStateException(
                    "Task references an unavailable Run");
        }

        toolCallMapper.interruptRunningOwned(
                task.getUserId(),
                runId);

        AgentRunStatus status = AgentRunStatus.valueOf(run.getStatus());

        if (status == AgentRunStatus.RUNNING) {
            runService.appendStep(
                    task.getUserId(),
                    runId,
                    "EXECUTION_INTERRUPTED",
                    AgentStepStatus.FAILED,
                    null,
                    null,
                    0);
            runService.markFailed(
                    task.getUserId(),
                    runId,
                    "AGENT_EXECUTION_INTERRUPTED",
                    "执行进程已失联，请重新发起请求");

            finishLockedTask(task, "FAILED");

        } else {
            // 已经完成的 Run 不能被改成 FAILED。
            finishLockedTask(
                    task,
                    status == AgentRunStatus.FAILED
                            ? "FAILED"
                            : "SUCCEEDED");
        }

        return true;
    }

    private void finishLockedTask(
            AgentRunTask task,
            String state) {

        int changed = taskMapper.finish(
                task.getRunId(),
                task.getUserId(),
                task.getExecutionToken(),
                state);

        if (changed != 1) {
            throw new IllegalStateException(
                    "Agent task state changed unexpectedly");
        }
    }

}
