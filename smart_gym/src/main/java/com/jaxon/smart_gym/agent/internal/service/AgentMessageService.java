package com.jaxon.smart_gym.agent.internal.service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.jaxon.smart_gym.agent.internal.domain.AgentMessageRole;
import com.jaxon.smart_gym.agent.internal.dto.AgentFeedbackResponse;
import com.jaxon.smart_gym.agent.internal.dto.AgentMessageCursorResponse;
import com.jaxon.smart_gym.agent.internal.dto.AgentMessageResponse;
import com.jaxon.smart_gym.agent.internal.entity.AgentConversation;
import com.jaxon.smart_gym.agent.internal.entity.AgentFeedback;
import com.jaxon.smart_gym.agent.internal.entity.AgentMessage;
import com.jaxon.smart_gym.agent.internal.mapper.AgentConversationMapper;
import com.jaxon.smart_gym.agent.internal.mapper.AgentFeedbackMapper;
import com.jaxon.smart_gym.agent.internal.mapper.AgentMessageMapper;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.response.PageResponse;

import tools.jackson.databind.json.JsonMapper;

@Service
public class AgentMessageService {

    private final AgentMessageMapper messageMapper;
    private final AgentConversationMapper conversationMapper;
    private final AgentFeedbackMapper feedbackMapper;
    private final JsonMapper json;

    public AgentMessageService(
            AgentMessageMapper messageMapper,
            AgentConversationMapper conversationMapper,
            AgentFeedbackMapper feedbackMapper,
            JsonMapper json) {
        this.messageMapper = messageMapper;
        this.conversationMapper = conversationMapper;
        this.feedbackMapper = feedbackMapper;
        this.json = json;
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

        List<AgentMessageResponse> items = toResponses(userId, conversationId, records);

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

    @Transactional(readOnly = true)
    public AgentMessageCursorResponse listMessagesByCursor(
            Long userId,
            String conversationId,
            Integer beforeSequenceNo,
            long pageSize) {

        if (pageSize < 1 || pageSize > 100
                || (beforeSequenceNo != null && beforeSequenceNo <= 0)) {
            throw new BusinessException(
                    "VALIDATION_ERROR",
                    "pageSize 必须在 1～100 之间，beforeSequenceNo 必须大于 0",
                    HttpStatus.UNPROCESSABLE_CONTENT);
        }

        // 沿用可见会话检查：
        // 允许读取归档会话，禁止读取已删除或他人的会话。
        AgentConversation conversation = conversationMapper.selectOwnedVisible(
                userId,
                conversationId);

        if (conversation == null) {
            throw new BusinessException(
                    "RESOURCE_NOT_FOUND",
                    "Agent 会话不存在",
                    HttpStatus.NOT_FOUND);
        }

        LambdaQueryWrapper<AgentMessage> query = new LambdaQueryWrapper<AgentMessage>()
                .eq(
                        AgentMessage::getConversationId,
                        conversationId);

        if (beforeSequenceNo != null) {
            query.lt(
                    AgentMessage::getSequenceNo,
                    beforeSequenceNo);
        }

        // pageSize 已限定为 1～100，
        // 这里拼接的是校验后的整数。
        query.orderByDesc(AgentMessage::getSequenceNo)
                .last("LIMIT " + (pageSize + 1));

        List<AgentMessage> records = new ArrayList<>(
                messageMapper.selectList(query));

        boolean hasMore = records.size() > pageSize;

        if (hasMore) {
            // 去掉仅用来判断 hasMore 的额外一条，
            // 下一次查询时再返回它。
            records = new ArrayList<>(
                    records.subList(0, (int) pageSize));
        }

        // 数据库先取最近的一批，
        // 响应按从旧到新的顺序展示。
        Collections.reverse(records);

        List<AgentMessageResponse> items = toResponses(userId, conversationId, records);

        Integer nextBeforeSequenceNo = hasMore
                ? records.getFirst().getSequenceNo()
                : null;

        return new AgentMessageCursorResponse(
                items,
                hasMore,
                nextBeforeSequenceNo);
    }

    private List<AgentMessageResponse> toResponses(Long userId, String conversationId, List<AgentMessage> records) {
        if (records.isEmpty()) return List.of();
        // 每页一次批量查询，页码和游标模式使用同一映射，避免逐条查询评价。
        Map<String, AgentFeedbackResponse> feedbacks = feedbackMapper.selectList(
                new LambdaQueryWrapper<AgentFeedback>()
                        .eq(AgentFeedback::getUserId, userId)
                        .eq(AgentFeedback::getConversationId, conversationId)
                        .in(AgentFeedback::getMessageId, records.stream().map(AgentMessage::getId).toList()))
                .stream().map(item -> AgentFeedbackResponse.from(item, json))
                .collect(Collectors.toMap(AgentFeedbackResponse::messageId, Function.identity()));
        return records.stream().map(message -> new AgentMessageResponse(
                message.getId(), message.getConversationId(), message.getRunId(), message.getSequenceNo(),
                message.getRole(), message.getContent(),
                message.getCreatedAt() == null ? null : message.getCreatedAt().atOffset(ZoneOffset.UTC),
                feedbacks.get(message.getId()))).toList();
    }

    private String newMessageId() {
        return "msg_"
                + UUID.randomUUID()
                        .toString()
                        .replace("-", "");
    }

}
