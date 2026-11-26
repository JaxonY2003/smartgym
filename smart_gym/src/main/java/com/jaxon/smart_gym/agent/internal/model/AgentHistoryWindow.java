package com.jaxon.smart_gym.agent.internal.model;

import java.util.List;

import com.jaxon.smart_gym.agent.internal.domain.AgentMessageRole;

/**
 * 一次 Run 选定的历史窗口。
 *
 * candidateMessageCount 只表示本次有限扫描中的候选数量，
 * 不表示整个会话的历史消息总数。
 */
public record AgentHistoryWindow(
        List<AgentChatMessage> messages,
        int candidateMessageCount,
        boolean candidateLimitReached,
        boolean messageLimitReached,
        boolean characterLimitReached) {

    public AgentHistoryWindow {
        messages = List.copyOf(messages);

        if (candidateMessageCount < messages.size()) {
            throw new IllegalArgumentException(
                    "候选消息数量不能小于选中消息数量");
        }

        for (AgentChatMessage message : messages) {
            if (message.role() != AgentMessageRole.USER
                    && message.role() != AgentMessageRole.ASSISTANT) {

                throw new IllegalArgumentException(
                        "历史窗口只能包含 USER 和 ASSISTANT 消息");
            }

            if (message.content() == null
                    || message.content().isBlank()) {

                throw new IllegalArgumentException(
                        "历史窗口不能包含空消息");
            }
        }
    }

    public static AgentHistoryWindow empty() {
        return new AgentHistoryWindow(
                List.of(),
                0,
                false,
                false,
                false);
    }

    public int messageCount() {
        return messages.size();
    }

    /**
     * 与 String.length() 保持一致，按 UTF-16 code unit 计算。
     *
     * 这是历史文本长度，不是模型 Token 数。
     */
    public long characterCount() {
        return messages.stream()
                .mapToLong(message -> message.content().length())
                .sum();
    }

    /**
     * 本次候选中没有进入模型历史的消息数量。
     *
     * 包括不完整轮次、无效消息和预算裁剪产生的舍弃。
     */
    public int discardedMessageCount() {
        return candidateMessageCount - messages.size();
    }
}