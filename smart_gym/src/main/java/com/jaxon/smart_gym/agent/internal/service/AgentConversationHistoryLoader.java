package com.jaxon.smart_gym.agent.internal.service;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.jaxon.smart_gym.agent.internal.domain.AgentConversationStatus;
import com.jaxon.smart_gym.agent.internal.domain.AgentMessageRole;
import com.jaxon.smart_gym.agent.internal.entity.AgentConversation;
import com.jaxon.smart_gym.agent.internal.entity.AgentMessage;
import com.jaxon.smart_gym.agent.internal.mapper.AgentConversationMapper;
import com.jaxon.smart_gym.agent.internal.mapper.AgentMessageMapper;
import com.jaxon.smart_gym.agent.internal.model.AgentHistoryWindow;
import com.jaxon.smart_gym.common.exception.BusinessException;

@Service
public class AgentConversationHistoryLoader {

    private final AgentConversationMapper conversationMapper;
    private final AgentMessageMapper messageMapper;
    private final AgentHistoryWindowPolicy windowPolicy;

    public AgentConversationHistoryLoader(
            AgentConversationMapper conversationMapper,
            AgentMessageMapper messageMapper,
            AgentHistoryWindowPolicy windowPolicy) {

        this.conversationMapper = conversationMapper;
        this.messageMapper = messageMapper;
        this.windowPolicy = windowPolicy;
    }

    /**
     * 这里只执行数据库读取，不包含模型调用。
     *
     * 四个参数均由本次已认领的服务端执行上下文提供。
     */
    @Transactional(readOnly = true, timeout = 3)
    public AgentHistoryWindow loadWindow(
            Long userId,
            String conversationId,
            String runId,
            String requestMessageId) {

        if (userId == null
                || !hasText(conversationId)
                || !hasText(runId)
                || !hasText(requestMessageId)) {

            throw notFound();
        }

        AgentConversation conversation = conversationMapper.selectOne(
                new LambdaQueryWrapper<AgentConversation>()
                        .eq(
                                AgentConversation::getId,
                                conversationId)
                        .eq(
                                AgentConversation::getUserId,
                                userId)
                        .eq(
                                AgentConversation::getStatus,
                                AgentConversationStatus.ACTIVE.name()));

        if (conversation == null) {
            throw notFound();
        }

        /*
         * 锚点必须同时属于：
         * 当前会话、当前 Run、当前请求消息，
         * 并且必须是 USER 消息。
         */
        AgentMessage anchor = messageMapper.selectOne(
                new LambdaQueryWrapper<AgentMessage>()
                        .eq(
                                AgentMessage::getId,
                                requestMessageId)
                        .eq(
                                AgentMessage::getConversationId,
                                conversationId)
                        .eq(
                                AgentMessage::getRunId,
                                runId)
                        .eq(
                                AgentMessage::getRole,
                                AgentMessageRole.USER.name()));

        if (anchor == null
                || anchor.getSequenceNo() == null
                || anchor.getSequenceNo() <= 0) {

            throw notFound();
        }

        int fetchLimit = windowPolicy.candidateLimit() + 1;

        List<AgentMessage> candidates = messageMapper.selectList(
                new LambdaQueryWrapper<AgentMessage>()
                        .select(
                                AgentMessage::getId,
                                AgentMessage::getConversationId,
                                AgentMessage::getRunId,
                                AgentMessage::getSequenceNo,
                                AgentMessage::getRole,
                                AgentMessage::getContent)
                        .eq(
                                AgentMessage::getConversationId,
                                conversationId)
                        .lt(
                                AgentMessage::getSequenceNo,
                                anchor.getSequenceNo())
                        .in(
                                AgentMessage::getRole,
                                AgentMessageRole.USER.name(),
                                AgentMessageRole.ASSISTANT.name())
                        .orderByDesc(
                                AgentMessage::getSequenceNo)
                        .last("LIMIT " + fetchLimit));

        return windowPolicy.select(candidates);
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private BusinessException notFound() {
        return new BusinessException(
                "RESOURCE_NOT_FOUND",
                "Agent 会话或请求消息不存在",
                HttpStatus.NOT_FOUND);
    }
}