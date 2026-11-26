package com.jaxon.smart_gym.agent.internal.service;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.jaxon.smart_gym.agent.internal.domain.AgentConversationResponse;
import com.jaxon.smart_gym.agent.internal.domain.AgentConversationStatus;
import com.jaxon.smart_gym.agent.internal.domain.CreateConversationRequest;
import com.jaxon.smart_gym.agent.internal.entity.AgentConversation;
import com.jaxon.smart_gym.agent.internal.mapper.AgentConversationMapper;
import com.jaxon.smart_gym.agent.internal.mapper.AgentRunMapper;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.response.PageResponse;

@Service
public class AgentConversationService {

    private final AgentConversationMapper conversationMapper;
    private final AgentRunMapper runMapper;

    public AgentConversationService(AgentConversationMapper conversationMapper, AgentRunMapper runMapper) {
        this.conversationMapper = conversationMapper;
        this.runMapper = runMapper;
    }

    @Transactional
    public AgentConversationResponse create(Long userId, CreateConversationRequest request) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

        AgentConversation conversation = new AgentConversation();

        conversation.setId(newConversationId());
        conversation.setUserId(userId);
        conversation.setTitle(request.normalizedTitle());
        conversation.setStatus(AgentConversationStatus.ACTIVE.name());
        conversation.setLastMessageAt(null);
        conversation.setCreatedAt(now);
        conversation.setUpdatedAt(now);

        conversationMapper.insert(conversation);

        return toResponse(conversation);
    }

    public PageResponse<AgentConversationResponse> list(Long userId, long page, long pageSize,
            AgentConversationStatus status) {
        validatePage(page, pageSize);
        validateVisibleStatus(status);

        Page<AgentConversation> pageRequest = new Page<>(page, pageSize);

        LambdaQueryWrapper<AgentConversation> wrapper = new LambdaQueryWrapper<>();
        wrapper
                .eq(AgentConversation::getUserId, userId)
                .eq(AgentConversation::getStatus, status.name())
                .orderByDesc(AgentConversation::getLastMessageAt)
                .orderByDesc(AgentConversation::getCreatedAt)
                .orderByDesc(AgentConversation::getId);

        Page<AgentConversation> result = conversationMapper.selectPage(pageRequest, wrapper);

        List<AgentConversationResponse> items = result.getRecords()
                .stream()
                .map(this::toResponse)
                .toList();

        return PageResponse.of(items, result.getCurrent(), result.getSize(), result.getTotal());
    }

    public AgentConversationResponse getOwnedConversation(
            Long userId,
            String conversationId) {

        AgentConversation conversation = conversationMapper.selectOwnedVisible(userId, conversationId);

        if (conversation == null) {
            throw new BusinessException(
                    "RESOURCE_NOT_FOUND",
                    "Agent 会话不存在",
                    HttpStatus.NOT_FOUND);
        }

        return toResponse(conversation);
    }

    @Transactional
    public AgentConversationResponse rename(Long userId, String conversationId, String title) {
        AgentConversation conversation = conversationMapper.selectOwnedForUpdate(userId, conversationId);
        if (conversation == null || AgentConversationStatus.DELETED.name().equals(conversation.getStatus())) {
            throw new BusinessException("RESOURCE_NOT_FOUND", "Agent 会话不存在", HttpStatus.NOT_FOUND);
        }
        if (!title.equals(conversation.getTitle())) {
            LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
            conversationMapper.updateTitle(userId, conversation.getId(), title, now);
            conversation.setTitle(title);
            conversation.setUpdatedAt(now);
        }
        return toResponse(conversation);
    }

    @Transactional
    public AgentConversationResponse updateStatus(Long userId, String conversationId, AgentConversationStatus status) {
        validateVisibleStatus(status);
        return toResponse(changeStatus(userId, conversationId, status));
    }

    @Transactional
    public void delete(Long userId, String conversationId) {
        changeStatus(userId, conversationId, AgentConversationStatus.DELETED);
    }

    private AgentConversation changeStatus(Long userId, String conversationId, AgentConversationStatus target) {
        // 与新消息、草稿确认使用同一把会话行锁。Run 查询不加锁。
        AgentConversation conversation = conversationMapper.selectOwnedForUpdate(userId, conversationId);
        if (conversation != null && target.name().equals(conversation.getStatus())) {
            return conversation;
        }
        if (conversation == null || AgentConversationStatus.DELETED.name().equals(conversation.getStatus())) {
            throw new BusinessException("RESOURCE_NOT_FOUND", "Agent 会话不存在", HttpStatus.NOT_FOUND);
        }
        if (target != AgentConversationStatus.ACTIVE && runMapper.existsRunningInConversation(conversation.getId())) {
            throw new BusinessException("AGENT_CONVERSATION_BUSY", "对话仍在生成回复，请稍后重试", HttpStatus.CONFLICT);
        }

        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        conversationMapper.updateStatus(userId, conversation.getId(), target.name(), now);
        conversation.setStatus(target.name());
        conversation.setUpdatedAt(now);
        return conversation;
    }

    private void validateVisibleStatus(AgentConversationStatus status) {
        if (status != AgentConversationStatus.ACTIVE && status != AgentConversationStatus.ARCHIVED) {
            throw new BusinessException("VALIDATION_ERROR", "会话状态必须为 ACTIVE 或 ARCHIVED",
                    HttpStatus.UNPROCESSABLE_CONTENT);
        }
    }

    private AgentConversationResponse toResponse(AgentConversation conversation) {
        return new AgentConversationResponse(
                conversation.getId(),
                conversation.getTitle(),
                conversation.getStatus(),
                toUtc(conversation.getLastMessageAt()),
                toUtc(conversation.getCreatedAt()),
                toUtc(conversation.getUpdatedAt()));
    }

    private OffsetDateTime toUtc(LocalDateTime value) {
        return value == null
                ? null
                : value.atOffset(ZoneOffset.UTC);
    }

    private String newConversationId() {
        return "conv_" + UUID.randomUUID().toString().replace("-", "");
    }

    private void validatePage(long page, long pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new BusinessException(
                    "VALIDATION_ERROR",
                    "分页参数不合法",
                    HttpStatus.BAD_REQUEST);
        }
    }
}
