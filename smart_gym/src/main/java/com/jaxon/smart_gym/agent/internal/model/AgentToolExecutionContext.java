package com.jaxon.smart_gym.agent.internal.model;

import java.time.LocalDate;
import java.util.Objects;

/**
 * 当前工具调用使用的服务端执行上下文。
 *
 * 从 AgentTaskExecution 构造：
 * 1. 固定用户、Run、执行令牌和查询基准日期。
 * 2. 检查执行对象内部的数据是否一致。
 *
 * 实际执行资格仍由 AgentExecutionGuard 查询数据库后判定。
 *
 * 不应将该对象放入 Prompt、接口响应或工具返回结果。
 */
public final class AgentToolExecutionContext {

    private final Long userId;

    private final String runId;

    private final String executionToken;

    private final LocalDate referenceDateUtc;

    private AgentToolExecutionContext(
            Long userId,
            String runId,
            String executionToken,
            LocalDate referenceDateUtc) {
        this.userId = userId;
        this.runId = runId;
        this.executionToken = executionToken;
        this.referenceDateUtc = referenceDateUtc;
    }

    public static AgentToolExecutionContext from(
            AgentTaskExecution execution) {
        if (execution == null
                || execution.run() == null
                || execution.lease() == null) {
            throw new IllegalStateException(
                    "缺少 Agent 工具执行上下文");
        }

        var run = execution.run();
        var lease = execution.lease();

        if (lease.userId() == null || lease.userId() <= 0) {
            throw new IllegalStateException(
                    "Agent 执行租约缺少有效用户");
        }

        if (!hasText(run.getId())
                || !hasText(lease.runId())
                || !hasText(lease.token())) {

            throw new IllegalStateException(
                    "Agent 执行上下文缺少 Run 或执行令牌");
        }

        if (!Objects.equals(
                run.getUserId(),
                lease.userId())) {

            throw new IllegalStateException(
                    "Agent Run 与执行租约的用户不一致");
        }
        if (!Objects.equals(
                run.getId(),
                lease.runId())) {

            throw new IllegalStateException(
                    "Agent Run 与执行租约的 Run 不一致");
        }

        if (run.getCreatedAt() == null) {
            throw new IllegalStateException(
                    "Agent Run 缺少创建时间");
        }

        /*
         * 当前项目按 UTC 保存 AgentRun.createdAt。
         *
         * 使用持久 Run 的创建日期，确保同一 Run 在跨午夜恢复时，
         * “最近 N 天”的查询范围保持一致。
         */
        LocalDate referenceDateUtc = run.getCreatedAt().toLocalDate();

        return new AgentToolExecutionContext(
                lease.userId(),
                lease.runId(),
                lease.token(),
                referenceDateUtc);
    }

    public Long userId() {
        return userId;
    }

    public String runId() {
        return runId;
    }

    public String executionToken() {
        return executionToken;
    }

    public LocalDate referenceDateUtc() {
        return referenceDateUtc;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    /**
     * 避免默认日志输出泄露执行令牌。
     */
    @Override
    public String toString() {
        return "AgentToolExecutionContext["
                + "userId=" + userId
                + ", runId=" + runId
                + ", referenceDateUtc=" + referenceDateUtc
                + ", executionToken=<redacted>"
                + "]";
    }

}
