package com.jaxon.smart_gym.agent.internal.domain;

public enum AgentConfirmationStatus {

    /**
     * 当前 Run 不涉及需要用户确认的草稿。
     */
    NOT_REQUIRED,

    /**
     * 草稿已经生成，等待用户确认。
     */
    PENDING,

    /**
     * 用户已经确认。
     */
    CONFIRMED,

    /**
     * 用户拒绝。
     */
    REJECTED,

    /**
     * 草稿已经过期。
     */
    EXPIRED
}
