package com.jaxon.smart_gym.agent.internal.mapper;

import java.time.LocalDateTime;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.jaxon.smart_gym.agent.internal.entity.AgentRun;
import com.jaxon.smart_gym.agent.internal.model.AgentIntentPromptVersion;

@Mapper
public interface AgentRunMapper extends BaseMapper<AgentRun> {

    /**
     * 在当前事务中锁定属于当前用户的 Run。
     *
     * 查不到时，由 Service 统一返回 404。
     */
    @Select("""
            SELECT *
            FROM agent_run
            WHERE id = #{runId}
              AND user_id = #{userId}
            FOR UPDATE
            """)
    AgentRun selectOwnedForUpdate(
            @Param("userId") Long userId,
            @Param("runId") String runId);

    @Select("""
            SELECT EXISTS(SELECT 1 FROM agent_run
                WHERE conversation_id = #{conversationId} AND status = 'RUNNING')
            """)
    boolean existsRunningInConversation(@Param("conversationId") String conversationId);

    @Select("""
            SELECT id, version, content_sha256 AS contentSha256
            FROM prompt_version
            WHERE prompt_name = 'intent-classifier'
              AND ((#{pinnedId,jdbcType=BIGINT} IS NULL AND enabled = 1) OR id = #{pinnedId,jdbcType=BIGINT})
            """)
    AgentIntentPromptVersion selectIntentPromptVersion(@Param("pinnedId") Long pinnedId);

    @Update("""
            UPDATE agent_run
            SET prompt_version_id = #{versionId}
            WHERE user_id = #{userId} AND id = #{runId}
              AND status = 'RUNNING' AND prompt_version_id IS NULL
            """)
    int pinPromptVersion(@Param("userId") Long userId, @Param("runId") String runId, @Param("versionId") Long versionId);

    /**
     * 终结一份待确认的草稿。
     *
     * 即便已经持有行锁，仍然限制旧状态，
     * 防止未来其他调用路径覆盖已经完成的决定。
     */
    @Update("""
            UPDATE agent_run
            SET status = #{targetStatus},
                confirmation_status = #{confirmationStatus},
                completed_at = #{completedAt},
                updated_at = #{completedAt}
            WHERE id = #{runId}
              AND user_id = #{userId}
              AND draft_type = #{draftType}
              AND status = 'WAITING_CONFIRMATION'
              AND confirmation_status = 'PENDING'
            """)
    int finishPendingConfirmation(
            @Param("userId") Long userId,
            @Param("runId") String runId,
            @Param("draftType") String draftType,
            @Param("targetStatus") String targetStatus,
            @Param("confirmationStatus") String confirmationStatus,
            @Param("completedAt") LocalDateTime completedAt);

    @Select("""
            SELECT *
            FROM agent_run
            WHERE request_message_id = #{requestMessageId}
            """)
    AgentRun selectByRequestMessageId(
            @Param("requestMessageId") String requestMessageId);
}
