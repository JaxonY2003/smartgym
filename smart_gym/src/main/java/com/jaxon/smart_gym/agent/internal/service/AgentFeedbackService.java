package com.jaxon.smart_gym.agent.internal.service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.jaxon.smart_gym.agent.internal.dto.AgentFeedbackResponse;
import com.jaxon.smart_gym.agent.internal.dto.SubmitAgentFeedbackRequest;
import com.jaxon.smart_gym.agent.internal.entity.AgentFeedback;
import com.jaxon.smart_gym.agent.internal.mapper.AgentConversationMapper;
import com.jaxon.smart_gym.agent.internal.mapper.AgentFeedbackMapper;
import com.jaxon.smart_gym.agent.internal.mapper.AgentMessageMapper;
import com.jaxon.smart_gym.common.exception.BusinessException;

import lombok.RequiredArgsConstructor;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class AgentFeedbackService {
    private final AgentConversationMapper conversationMapper;
    private final AgentMessageMapper messageMapper;
    private final AgentFeedbackMapper feedbackMapper;
    private final JsonMapper json;

    @Transactional(readOnly = true)
    public AgentFeedbackResponse get(Long userId, String conversationId, String messageId) {
        if (conversationMapper.selectOwnedVisible(userId, conversationId) == null) {
            throw new BusinessException("RESOURCE_NOT_FOUND", "Agent 会话不存在", HttpStatus.NOT_FOUND);
        }
        var message = messageMapper.selectById(messageId);
        if (message == null || !conversationId.equals(message.getConversationId())) {
            throw new BusinessException("RESOURCE_NOT_FOUND", "Agent 消息不存在", HttpStatus.NOT_FOUND);
        }
        var feedback = feedbackMapper.selectOne(new LambdaQueryWrapper<AgentFeedback>()
                .eq(AgentFeedback::getUserId, userId).eq(AgentFeedback::getMessageId, messageId));
        return feedback == null ? null : AgentFeedbackResponse.from(feedback, json);
    }

    @Transactional
    public AgentFeedbackResponse submit(Long userId, String conversationId, SubmitAgentFeedbackRequest request) {
        // 与归档、删除及其他评价共享会话行锁，并发请求在此串行检查和写入。
        var conversation = conversationMapper.selectOwnedForUpdate(userId, conversationId);
        if (conversation == null || !List.of("ACTIVE", "ARCHIVED").contains(conversation.getStatus())) {
            throw new BusinessException("RESOURCE_NOT_FOUND", "Agent 会话不存在", HttpStatus.NOT_FOUND);
        }
        var message = messageMapper.selectById(request.messageId());
        if (message == null || !conversationId.equals(message.getConversationId())) {
            throw new BusinessException("RESOURCE_NOT_FOUND", "Agent 消息不存在", HttpStatus.NOT_FOUND);
        }
        if (!"ASSISTANT".equals(message.getRole())) {
            throw new BusinessException("AGENT_FEEDBACK_MESSAGE_INVALID", "只能评价 Agent 的回答",
                    HttpStatus.UNPROCESSABLE_CONTENT);
        }

        List<String> tags = request.tags() == null ? List.of()
                : request.tags().stream().map(String::strip).distinct().sorted().toList();
        String comment = request.comment() == null || request.comment().isBlank() ? null : request.comment().strip();
        var existing = feedbackMapper.selectOne(new LambdaQueryWrapper<AgentFeedback>()
                .eq(AgentFeedback::getUserId, userId)
                .eq(AgentFeedback::getMessageId, request.messageId()));
        if (existing != null) {
            var saved = AgentFeedbackResponse.from(existing, json);
            if (saved.rating().equals(request.rating().intValueExact()) && saved.tags().equals(tags)
                    && Objects.equals(saved.comment(), comment)) {
                return saved;
            }
            throw new BusinessException("AGENT_FEEDBACK_ALREADY_SUBMITTED", "该回答已评价，暂不支持修改",
                    HttpStatus.CONFLICT);
        }
        if (!"ACTIVE".equals(conversation.getStatus())) {
            throw new BusinessException("AGENT_CONVERSATION_ARCHIVED", "归档会话只能查看已有评价",
                    HttpStatus.CONFLICT);
        }

        var feedback = new AgentFeedback();
        feedback.setUserId(userId);
        feedback.setConversationId(conversationId);
        feedback.setMessageId(request.messageId());
        feedback.setRating(request.rating().intValueExact());
        feedback.setTagsJson(json.writeValueAsString(tags));
        feedback.setComment(comment);
        feedback.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC).truncatedTo(java.time.temporal.ChronoUnit.MILLIS));
        feedbackMapper.insert(feedback);
        return AgentFeedbackResponse.from(feedback, json);
    }
}
