package com.jaxon.smart_gym.agent.internal.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.agent.internal.model.AgentToolExecutionContext;

/**
 * 工具执行相关的短事务边界。
 */
@Service
public class AgentToolExecutionService {
    private final AgentExecutionGuard executionGuard;

    public AgentToolExecutionService(
            AgentExecutionGuard executionGuard) {

        this.executionGuard = executionGuard;
    }

    /**
     * 检查当前执行者是否仍持有有效执行资格。
     *
     * 本方法返回时，独立事务已经结束，数据库锁已经释放。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = false, timeout = 3)
    public void verifyLease(
            AgentToolExecutionContext context) {

        if (context == null) {
            throw new IllegalStateException(
                    "缺少 Agent 工具执行上下文");
        }

        executionGuard.lock(context.userId(), context.runId(), context.executionToken());
    }

}
