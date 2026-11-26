package com.jaxon.smart_gym.agent.internal.model;

import com.jaxon.smart_gym.agent.internal.domain.AgentMessageRole;

/**
 * Agent 内部使用的历史消息，不暴露数据库字段，也不绑定 Spring AI 的 Message 类型。
 */
public record AgentChatMessage(
        AgentMessageRole role,
        String content) {
}
