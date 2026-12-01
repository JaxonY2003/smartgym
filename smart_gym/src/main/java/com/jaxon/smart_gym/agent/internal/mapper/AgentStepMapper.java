package com.jaxon.smart_gym.agent.internal.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.jaxon.smart_gym.agent.internal.entity.AgentStep;

@Mapper 
public interface AgentStepMapper extends BaseMapper<AgentStep>{

    /** 仅承接当前消息之前最近一条助手回复，不能跨用户或越过其他任务回捞旧餐。 */
    @Select("""
            SELECT s.output_json FROM agent_message anchor
            JOIN agent_run current_run ON current_run.id=anchor.run_id
                AND current_run.conversation_id=anchor.conversation_id AND current_run.user_id=#{userId}
            JOIN agent_message previous ON previous.conversation_id=anchor.conversation_id
                AND previous.sequence_no<anchor.sequence_no AND previous.role='ASSISTANT'
            JOIN agent_run previous_run ON previous_run.id=previous.run_id
                AND previous_run.conversation_id=anchor.conversation_id AND previous_run.user_id=#{userId}
            LEFT JOIN agent_step s ON s.run_id=previous_run.id AND s.node='MEAL_RECORD_PENDING'
                AND s.status='SUCCESS' AND previous_run.status='COMPLETED' AND previous_run.intent='MEAL_RECORD'
            WHERE anchor.id=#{messageId} AND anchor.run_id=#{runId} AND anchor.role='USER'
              AND anchor.conversation_id=#{conversationId}
            ORDER BY previous.sequence_no DESC, s.step_no DESC LIMIT 1
            """)
    String selectPendingMeal(@Param("userId") Long userId, @Param("conversationId") String conversationId,
            @Param("runId") String runId, @Param("messageId") String messageId);

    /** 只读取当前用户已保存计划关联的成功需求快照，兼容普通、联合及再次修订的计划。 */
    @Select("""
            SELECT s.*
            FROM workout_plan p
            JOIN agent_run r ON r.id = p.confirmed_run_id AND r.user_id = p.user_id
            JOIN agent_step s ON s.run_id = r.id
            WHERE p.id = #{planId} AND p.user_id = #{userId} AND p.deleted_at IS NULL
              AND r.status = 'CONFIRMED'
              AND s.node = 'RESOLVE_WORKOUT_REQUIREMENTS' AND s.status = 'SUCCESS'
            """)
    List<AgentStep> selectWorkoutRequirementsForPlan(
            @Param("userId") Long userId, @Param("planId") Long planId);

    /*
    查询某一次 Agent Run 当前最大的步骤序号
    */
    @Select("""
            SELECT COALESCE(MAX(step_no), 0)
            FROM agent_step
            WHERE run_id = #{runId}
            """)
    Integer selectMaxStepNo(String runId);
}
