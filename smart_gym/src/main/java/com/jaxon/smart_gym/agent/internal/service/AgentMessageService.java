package com.jaxon.smart_gym.agent.internal.service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.jaxon.smart_gym.agent.internal.domain.AgentMessageRole;
import com.jaxon.smart_gym.agent.internal.dto.AgentMessageResponse;
import com.jaxon.smart_gym.agent.internal.entity.AgentConversation;
import com.jaxon.smart_gym.agent.internal.entity.AgentMessage;
import com.jaxon.smart_gym.agent.internal.mapper.AgentConversationMapper;
import com.jaxon.smart_gym.agent.internal.mapper.AgentMessageMapper;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.response.PageResponse;

@Service
public class AgentMessageService {

    private final AgentMessageMapper messageMapper;
    private final AgentConversationMapper conversationMapper;

    public AgentMessageService(
            AgentMessageMapper messageMapper,
            AgentConversationMapper conversationMapper) {
        this.messageMapper = messageMapper;
        this.conversationMapper = conversationMapper;
    }

    @Transactional(readOnly = true)
    public PageResponse<AgentMessageResponse> listMessages(
            Long userId,
            String conversationId,
            long page,
            long pageSize) {

        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new BusinessException(
                    "VALIDATION_ERROR",
                    "page 必须大于等于 1，pageSize 必须在 1～100 之间",
                    HttpStatus.UNPROCESSABLE_CONTENT);
        }

        // 先检查归属，不能仅凭 conversationId 查询消息。
        AgentConversation conversation = conversationMapper.selectOwnedVisible(userId, conversationId);

        if (conversation == null) {
            throw new BusinessException(
                    "RESOURCE_NOT_FOUND",
                    "Agent 会话不存在",
                    HttpStatus.NOT_FOUND);
        }

        Page<AgentMessage> result = messageMapper.selectPage(
                new Page<AgentMessage>(page, pageSize),
                new LambdaQueryWrapper<AgentMessage>()
                        .eq(
                                AgentMessage::getConversationId,
                                conversationId)
                        .orderByDesc(AgentMessage::getSequenceNo));

        // 倒序分页取得最近消息，再将这一页改成正常阅读顺序。
        List<AgentMessage> records = new ArrayList<>(result.getRecords());

        Collections.reverse(records);

        List<AgentMessageResponse> items = records.stream()
                .map(message -> new AgentMessageResponse(
                        message.getId(),
                        message.getConversationId(),
                        message.getRunId(),
                        message.getSequenceNo(),
                        message.getRole(),
                        message.getContent(),
                        message.getCreatedAt() == null
                                ? null
                                : message.getCreatedAt()
                                        .atOffset(ZoneOffset.UTC)))
                .toList();

        return PageResponse.of(items, result.getCurrent(), result.getSize(), result.getTotal());

    }

    /**
     * 仅供写事务使用。
     *
     * MANDATORY 表示调用者必须已经开启事务。
     * 防止锁查询在没有事务的情况下执行完便立即释放。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public AgentConversation lockConversationForWrite(
            Long userId,
            String conversationId) {

        AgentConversation conversation = conversationMapper.selectOwnedActiveForUpdate(userId, conversationId);

        if (conversation == null) {
            throw new BusinessException(
                    "RESOURCE_NOT_FOUND",
                    "Agent 会话不存在",
                    HttpStatus.NOT_FOUND);
        }

        return conversation;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public AgentMessage findUserSubmissionForUpdate(
            String conversationId,
            String clientMessageId) {

        return messageMapper.selectUserSubmissionForUpdate(
                conversationId,
                clientMessageId);
    }

    @Transactional
    public AgentMessage saveUserMessage(
            Long userId,
            String conversationId,
            String content,
            String clientMessageId,
            String requestHash) {

        AgentConversation conversation = lockConversationForWrite(userId, conversationId);

        return appendMessage(
                conversation,
                AgentMessageRole.USER,
                null,
                content,
                clientMessageId,
                requestHash);
    }

    @Transactional
    public AgentMessage saveAssistantMessage(
            Long userId,
            String conversationId,
            String runId,
            String content) {

        AgentConversation conversation = lockConversationForWrite(userId, conversationId);

        return appendMessage(
                conversation,
                AgentMessageRole.ASSISTANT,
                runId,
                content,
                null,
                null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void bindUserMessageRun(
            String messageId,
            String runId) {
        int affectedRows = messageMapper.bindUserMessageRun(
                messageId,
                runId);

        if (affectedRows != 1) {
            throw new BusinessException(
                    "AGENT_MESSAGE_STATE_INVALID",
                    "用户消息与 Run 关联失败",
                    HttpStatus.CONFLICT);
        }
    }

    @Transactional(readOnly = true)
    public AgentMessage findAssistantMessage(
            Long userId,
            String runId) {

        return messageMapper.selectAssistantByOwnedRun(
                userId,
                runId);
    }

    /**
     * 调用前必须已锁住 conversation。
     *
     * 消息插入、会话序号递增、最后消息时间更新属于同一事务。
     */
    private AgentMessage appendMessage(
            AgentConversation conversation,
            AgentMessageRole role,
            String runId,
            String content,
            String clientMessageId,
            String requestHash) {

        Integer previousSequence = conversation.getLastMessageSequence();

        if (previousSequence == null
                || previousSequence < 0
                || previousSequence == Integer.MAX_VALUE) {
            throw new BusinessException(
                    "AGENT_MESSAGE_STATE_INVALID",
                    "会话消息序号异常",
                    HttpStatus.CONFLICT);
        }

        int nextSequence = previousSequence + 1;
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

        AgentMessage message = new AgentMessage();

        message.setId(newMessageId());
        message.setConversationId(conversation.getId());
        message.setRunId(runId);
        message.setSequenceNo(nextSequence);
        message.setRole(role.name());
        message.setContent(content);
        message.setClientMessageId(clientMessageId);
        message.setRequestHash(requestHash);
        message.setCreatedAt(now);

        messageMapper.insert(message);

        int affectedRows = conversationMapper.advanceMessageSequence(
                conversation.getUserId(),
                conversation.getId(),
                previousSequence,
                nextSequence,
                now);

        if (affectedRows != 1) {
            throw new BusinessException(
                    "AGENT_MESSAGE_STATE_INVALID",
                    "会话消息序号已变化",
                    HttpStatus.CONFLICT);
        }

        return message;
    }

    private String newMessageId() {
        return "msg_"
                + UUID.randomUUID()
                        .toString()
                        .replace("-", "");
    }

}
