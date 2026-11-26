package com.jaxon.smart_gym.agent.internal.service;

import java.util.Objects;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.jaxon.smart_gym.agent.internal.entity.AgentRun;
import com.jaxon.smart_gym.agent.internal.entity.AgentRunTask;
import com.jaxon.smart_gym.agent.internal.mapper.AgentRunMapper;
import com.jaxon.smart_gym.agent.internal.mapper.AgentRunTaskMapper;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class AgentExecutionGuard {

    private final AgentRunTaskMapper taskMapper;
    private final AgentRunMapper runMapper;

    @Transactional(propagation = Propagation.MANDATORY)
    public AgentRun lock(
            Long userId,
            String runId,
            String token) {

        if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalStateException(
                    "Execution writes require a writable transaction");
        }

        AgentRunTask task = taskMapper.selectForUpdate(runId);

        if (task == null
                || token == null
                || !"RUNNING".equals(task.getState())
                || !Objects.equals(task.getUserId(), userId)
                || !Objects.equals(task.getExecutionToken(), token)
                || task.getLeaseUntil() == null
                || !task.getLeaseUntil().isAfter(
                        taskMapper.databaseNow())) {

            throw new AgentExecutionLostException(runId);
        }

        // 统一执行写入的锁顺序：任务 → Run。
        AgentRun run = runMapper.selectOwnedForUpdate(
                userId,
                runId);

        if (run == null
                || !"RUNNING".equals(run.getStatus())) {
            throw new AgentExecutionLostException(runId);
        }
        return run;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void finish(
            Long userId,
            String runId,
            String token,
            boolean succeeded) {
        int changed = taskMapper.finish(runId, userId, token, succeeded ? "SUCCEEDED" : "FAILED");

        if (changed != 1) {
            throw new AgentExecutionLostException(runId);
        }
    }
}
