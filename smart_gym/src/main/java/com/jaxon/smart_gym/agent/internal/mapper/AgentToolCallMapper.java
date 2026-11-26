package com.jaxon.smart_gym.agent.internal.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.jaxon.smart_gym.agent.internal.entity.AgentToolCall;

@Mapper
public interface AgentToolCallMapper extends BaseMapper<AgentToolCall> {

    /**
     * 只读取属于当前用户的 Run 的工具记录。
     */
    @Select("""
            SELECT c.*
            FROM agent_tool_call c
            INNER JOIN agent_run r ON r.id = c.run_id
            WHERE c.run_id = #{runId}
              AND r.user_id = #{userId}
            ORDER BY c.created_at ASC, c.id ASC
            """)
    List<AgentToolCall> selectOwnedForRun(
            @Param("userId") Long userId,
            @Param("runId") String runId);

    /**
     * 只允许 RUNNING -> SUCCESS / FAILED。
     *
     * 租约与 Run 状态由调用本方法的事务服务提前锁定检查。
     */
    @Update("""
            UPDATE agent_tool_call
            SET status = #{status},
                response_json = #{responseJson},
                error_message = #{errorMessage},
                duration_ms = #{durationMs},
                updated_at = UTC_TIMESTAMP(3)
            WHERE run_id = #{runId}
              AND tool_call_id = #{toolCallId}
              AND tool_name = #{toolName}
              AND status = 'RUNNING'
            """)
    int finishRunning(
            @Param("runId") String runId,
            @Param("toolCallId") String toolCallId,
            @Param("toolName") String toolName,
            @Param("status") String status,
            @Param("responseJson") String responseJson,
            @Param("errorMessage") String errorMessage,
            @Param("durationMs") int durationMs);

    /**
     * 在 Run 结束时，清理仍未完成的工具调用。
     *
     * 只能从已经锁定 task -> Run 的事务中调用。
     * 此方法不会改变已经 SUCCESS / FAILED 的记录。
     */
    @Update("""
            UPDATE agent_tool_call c
            INNER JOIN agent_run r ON r.id = c.run_id
            SET c.status = 'FAILED',
                c.response_json = NULL,
                c.error_message = '本次查询随任务结束而中断',
                c.duration_ms = NULL,
                c.updated_at = UTC_TIMESTAMP(3)
            WHERE c.run_id = #{runId}
              AND r.user_id = #{userId}
              AND c.status = 'RUNNING'
            """)
    int interruptRunningOwned(
            @Param("userId") Long userId,
            @Param("runId") String runId);
}
