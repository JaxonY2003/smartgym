package com.jaxon.smart_gym.agent.internal.domain;

public enum AgentRunStatus {

    /**
     * Agent 正在执行。
     */
    RUNNING,

    /**
     * 普通问答或处理流程已经完成。
     */
    COMPLETED,

    /**
     * 已生成草稿，等待用户确认。
     */
    WAITING_CONFIRMATION,

    /**
     * 用户已经确认草稿并完成保存。
     */
    CONFIRMED,

    /**
     * 用户拒绝了草稿。
     */
    REJECTED,

    /**
     * 执行过程失败。
     */
    FAILED
}
