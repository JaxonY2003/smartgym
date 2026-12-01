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
import com.jaxon.smart_gym.agent.internal.mapper.AgentWorkoutTaskSnapshotMapper;
import com.jaxon.smart_gym.agent.internal.model.WorkoutTaskState;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.response.PageResponse;

import tools.jackson.databind.json.JsonMapper;

@Service
public class AgentConversationService {

    private final AgentConversationMapper conversationMapper;
    private final AgentRunMapper runMapper;
    private final AgentWorkoutTaskSnapshotMapper snapshots;
    private final JsonMapper json;

    public AgentConversationService(AgentConversationMapper conversationMapper, AgentRunMapper runMapper,
            AgentWorkoutTaskSnapshotMapper snapshots,
            JsonMapper json) {
        this.conversationMapper = conversationMapper;
        this.runMapper = runMapper;
        this.snapshots = snapshots;
        this.json = json;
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

    @Transactional(readOnly = true, timeout = 3)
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

        var response = toResponse(conversation);
        var snapshot = AgentConversationStatus.ACTIVE.name().equals(conversation.getStatus())
                ? snapshots.selectVisible(userId, conversationId, Integer.MAX_VALUE) : null;
        long dismissed = conversation.getWorkoutRevisionDismissedVersion() == null
                ? 0 : conversation.getWorkoutRevisionDismissedVersion();
        var revision = snapshot == null || snapshot.getStateVersion() <= dismissed ? null
                : WorkoutTaskStateStore.pendingRevision(json.readValue(snapshot.getStateJson(),
                        WorkoutTaskState.class));
        return new AgentConversationResponse(response.id(), response.title(), response.status(),
                response.lastMessageAt(), response.createAt(), response.updateAt(), revision);
    }

    /** 与消息写入使用相同的会话锁，退出时不修改历史快照。 */
    @Transactional
    public void dismissWorkoutRevision(Long userId, String conversationId) {
        var conversation = conversationMapper.selectOwnedActiveForUpdate(userId, conversationId);
        if (conversation == null) {
            throw new BusinessException("RESOURCE_NOT_FOUND", "Agent 会话不存在", HttpStatus.NOT_FOUND);
        }
        if (runMapper.existsRunningInConversation(conversationId)) {
            throw new BusinessException("AGENT_CONVERSATION_BUSY", "对话仍在生成回复，请稍后重试", HttpStatus.CONFLICT);
        }
        var snapshot = snapshots.selectHeadForUpdate(userId, conversationId);
        conversationMapper.dismissWorkoutRevision(userId, conversationId,
                snapshot == null ? 0 : snapshot.getStateVersion());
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
