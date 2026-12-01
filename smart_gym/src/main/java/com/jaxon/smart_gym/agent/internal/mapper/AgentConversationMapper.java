package com.jaxon.smart_gym.agent.internal.mapper;

import java.time.LocalDateTime;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.jaxon.smart_gym.agent.internal.entity.AgentConversation;

@Mapper
public interface AgentConversationMapper extends BaseMapper<AgentConversation> {

    @Select("""
            SELECT *
            FROM agent_conversation
            WHERE id =#{conversationId}
              AND user_id = #{userId}
              AND status = 'ACTIVE'
            FOR UPDATE
            """)
    AgentConversation selectOwnedActiveForUpdate(
            @Param("userId") Long userId,
            @Param("conversationId") String conversationId);

    @Select("""
            SELECT * FROM agent_conversation
            WHERE id = #{conversationId} AND user_id = #{userId}
              AND status IN ('ACTIVE', 'ARCHIVED')
            """)
    AgentConversation selectOwnedVisible(@Param("userId") Long userId,
            @Param("conversationId") String conversationId);

    @Select("""
            SELECT * FROM agent_conversation
            WHERE id = #{conversationId} AND user_id = #{userId}
            FOR UPDATE
            """)
    AgentConversation selectOwnedForUpdate(@Param("userId") Long userId,
            @Param("conversationId") String conversationId);

    @Update("""
            UPDATE agent_conversation
            SET workout_revision_dismissed_version = GREATEST(workout_revision_dismissed_version, #{version})
            WHERE id = #{conversationId} AND user_id = #{userId} AND status = 'ACTIVE'
            """)
    int dismissWorkoutRevision(@Param("userId") Long userId,
            @Param("conversationId") String conversationId, @Param("version") long version);

    @Update("""
            UPDATE agent_conversation SET title = #{title}, updated_at = #{now}
            WHERE id = #{conversationId} AND user_id = #{userId}
            """)
    int updateTitle(@Param("userId") Long userId, @Param("conversationId") String conversationId,
            @Param("title") String title, @Param("now") LocalDateTime now);

    @Update("""
            UPDATE agent_conversation SET status = #{status}, updated_at = #{now}
            WHERE id = #{conversationId} AND user_id = #{userId}
            """)
    int updateStatus(@Param("userId") Long userId, @Param("conversationId") String conversationId,
            @Param("status") String status, @Param("now") LocalDateTime now);

    @Update("""
            UPDATE agent_conversation
            SET last_message_sequence = #{nextSequence},
                last_message_at = #{now},
                updated_at = #{now}
            WHERE id = #{conversationId}
              AND user_id = #{userId}
              AND status = 'ACTIVE'
              AND last_message_sequence = #{previousSequence}
            """)
    int advanceMessageSequence(
            @Param("userId") Long userId,
            @Param("conversationId") String conversationId,
            @Param("previousSequence") int previousSequence,
            @Param("nextSequence") int nextSequence,
            @Param("now") LocalDateTime now);
}
