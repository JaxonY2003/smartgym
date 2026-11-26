package com.jaxon.smart_gym.agent.internal.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.jaxon.smart_gym.agent.internal.entity.AgentWorkoutTaskSnapshot;

@Mapper
public interface AgentWorkoutTaskSnapshotMapper
        extends BaseMapper<AgentWorkoutTaskSnapshot> {

    /**
     * 同时校验用户、会话、Run、请求消息的关联，
     * 并取得本轮请求锚点。
     */
    @Select("""
            SELECT m.sequence_no
            FROM agent_conversation c
            JOIN agent_run r
              ON r.conversation_id = c.id
            JOIN agent_message m
              ON m.id = r.request_message_id
            WHERE c.id = #{conversationId}
              AND c.user_id = #{userId}
              AND c.status = 'ACTIVE'
              AND r.id = #{runId}
              AND r.user_id = #{userId}
              AND r.request_message_id = #{requestMessageId}
              AND m.conversation_id = c.id
              AND m.run_id = r.id
              AND m.role = 'USER'
            """)
    Integer selectRequestAnchor(
            @Param("userId") Long userId,
            @Param("conversationId") String conversationId,
            @Param("runId") String runId,
            @Param("requestMessageId") String requestMessageId);

    /**
     * 只读取当前用户请求之前已经发布的状态。
     */
    @Select("""
            SELECT *
            FROM agent_workout_task_snapshot
            WHERE user_id = #{userId}
              AND conversation_id = #{conversationId}
              AND published_sequence_no < #{anchor}
            ORDER BY published_sequence_no DESC
            LIMIT 1
            """)
    AgentWorkoutTaskSnapshot selectVisible(
            @Param("userId") Long userId,
            @Param("conversationId") String conversationId,
            @Param("anchor") int anchor);

    /**
     * 完成事务中的当前读。
     *
     * 调用前必须先锁住所属会话。
     */
    @Select("""
            SELECT *
            FROM agent_workout_task_snapshot
            WHERE user_id = #{userId}
              AND conversation_id = #{conversationId}
            ORDER BY state_version DESC
            LIMIT 1
            FOR UPDATE
            """)
    AgentWorkoutTaskSnapshot selectHeadForUpdate(
            @Param("userId") Long userId,
            @Param("conversationId") String conversationId);
}