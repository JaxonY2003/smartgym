package com.jaxon.smart_gym.agent.internal.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.jaxon.smart_gym.agent.internal.entity.AgentMessage;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface AgentMessageMapper extends BaseMapper<AgentMessage> {

    /*
     * 查询某个会话当前最大的消息序号
     */
    @Select("""
            SELECT COALESCE(MAX(sequence_no), 0)
            FROM agent_message
            WHERE conversation_id = #{conversationId}
            """)
    Integer selectMaxSequenceNo(@Param("conversationId") String conversationId);

    @Select("""
            SELECT *
            FROM agent_message
            WHERE conversation_id = #{conversationId}
              AND client_message_id = #{clientMessageId}
              AND role = 'USER'
            FOR UPDATE
            """)
    AgentMessage selectUserSubmissionForUpdate(
            @Param("conversationId") String conversationId,
            @Param("clientMessageId") String clientMessageId);

    @Update("""
            UPDATE agent_message
            SET run_id = #{runId}
            WHERE id = #{messageId}
              AND role = 'USER'
              AND run_id IS NULL
            """)
    int bindUserMessageRun(
            @Param("messageId") String messageId,
            @Param("runId") String runId);

    @Select("""
            SELECT m.*
            FROM agent_message m
            INNER JOIN agent_run r
                    ON r.id = m.run_id
                  AND r.conversation_id = m.conversation_id
            WHERE r.id = #{runId}
              AND r.user_id = #{userId}
              AND m.role = 'ASSISTANT'
            ORDER BY m.sequence_no DESC
            LIMIT 1
            """)
    AgentMessage selectAssistantByOwnedRun(
            @Param("userId") Long userId,
            @Param("runId") String runId);

}
