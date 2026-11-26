package com.jaxon.smart_gym.agent.internal.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.jaxon.smart_gym.agent.internal.domain.AgentMessageRole;
import com.jaxon.smart_gym.agent.internal.entity.AgentMessage;
import com.jaxon.smart_gym.agent.internal.model.AgentChatMessage;
import com.jaxon.smart_gym.agent.internal.model.AgentHistoryWindow;

@Component
public class AgentHistoryWindowPolicy {

    private final int maxMessages;
    private final int maxCharacters;
    private final int candidateLimit;

    public AgentHistoryWindowPolicy(
            @Value("${smartgym.agent.history.max-messages:20}") int maxMessages,

            @Value("${smartgym.agent.history.max-characters:12000}") int maxCharacters,

            @Value("${smartgym.agent.history.candidate-limit:80}") int candidateLimit) {

        if (maxMessages < 2 || maxMessages > 100) {
            throw new IllegalArgumentException(
                    "history.max-messages 必须在 2～100 之间");
        }

        if (maxCharacters < 1 || maxCharacters > 200_000) {
            throw new IllegalArgumentException(
                    "history.max-characters 必须在 1～200000 之间");
        }

        if (candidateLimit < maxMessages
                || candidateLimit > 200) {

            throw new IllegalArgumentException(
                    "history.candidate-limit 必须不小于 max-messages，"
                            + "且不能大于 200");
        }

        this.maxMessages = maxMessages;
        this.maxCharacters = maxCharacters;
        this.candidateLimit = candidateLimit;
    }

    public int candidateLimit() {
        return candidateLimit;
    }

    /**
     * 输入必须按 sequenceNo 降序。
     *
     * 数据库最多读取 candidateLimit + 1 条：
     * 前 candidateLimit 条参与选择，
     * 多出来的一条只用于判断扫描范围之外是否还有历史。
     */
    public AgentHistoryWindow select(
            List<AgentMessage> newestFirst) {

        int candidateCount = Math.min(
                newestFirst.size(),
                candidateLimit);

        boolean candidateLimitReached = newestFirst.size() > candidateLimit;

        Map<String, List<AgentMessage>> messagesByRun = new HashMap<>();

        for (int index = 0; index < candidateCount; index++) {
            AgentMessage message = newestFirst.get(index);

            if (message == null || !hasText(message.getRunId())) {
                continue;
            }

            messagesByRun.computeIfAbsent(
                    message.getRunId(),
                    ignored -> new ArrayList<>())
                    .add(message);
        }

        List<Turn> turns = new ArrayList<>();

        for (List<AgentMessage> messages : messagesByRun.values()) {
            Turn turn = completeTurn(messages);

            if (turn != null) {
                turns.add(turn);
            }
        }

        // 优先选择最近已经形成完整问答的轮次。
        turns.sort(
                Comparator.comparingInt(Turn::lastSequence)
                        .reversed());

        List<AgentMessage> selected = new ArrayList<>();

        long selectedCharacters = 0;
        boolean messageLimitReached = false;
        boolean characterLimitReached = false;

        for (Turn turn : turns) {
            boolean exceedsMessages = selected.size() + 2 > maxMessages;

            boolean exceedsCharacters = selectedCharacters + turn.characterCount() > maxCharacters;

            if (exceedsMessages || exceedsCharacters) {
                messageLimitReached = exceedsMessages;
                characterLimitReached = exceedsCharacters;

                // 不跨过这个轮次，继续寻找更早且更短的内容。
                break;
            }

            selected.add(turn.user());
            selected.add(turn.assistant());

            selectedCharacters += turn.characterCount();
        }

        // 恢复数据库中的实际消息顺序。
        selected.sort(
                Comparator.comparingInt(
                        AgentMessage::getSequenceNo));

        List<AgentChatMessage> history = selected.stream()
                .map(message -> new AgentChatMessage(
                        AgentMessageRole.valueOf(message.getRole()),
                        message.getContent()))
                .toList();

        return new AgentHistoryWindow(
                history,
                candidateCount,
                candidateLimitReached,
                messageLimitReached,
                characterLimitReached);
    }

    private Turn completeTurn(
            List<AgentMessage> messages) {

        // 本版只接收一问一答的完整轮次。
        if (messages.size() != 2) {
            return null;
        }

        AgentMessage user = null;
        AgentMessage assistant = null;

        for (AgentMessage message : messages) {
            if (message.getSequenceNo() == null
                    || message.getSequenceNo() <= 0
                    || !hasText(message.getContent())) {

                return null;
            }

            if (AgentMessageRole.USER.name()
                    .equals(message.getRole())) {

                if (user != null) {
                    return null;
                }

                user = message;

            } else if (AgentMessageRole.ASSISTANT.name()
                    .equals(message.getRole())) {

                if (assistant != null) {
                    return null;
                }

                assistant = message;

            } else {
                return null;
            }
        }

        if (user == null || assistant == null) {
            return null;
        }

        if (user.getSequenceNo() >= assistant.getSequenceNo()) {

            return null;
        }

        return new Turn(user, assistant);
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private record Turn(
            AgentMessage user,
            AgentMessage assistant) {

        int lastSequence() {
            return assistant.getSequenceNo();
        }

        long characterCount() {
            return (long) user.getContent().length()
                    + assistant.getContent().length();
        }
    }
}