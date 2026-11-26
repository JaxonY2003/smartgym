package com.jaxon.smart_gym.agent.internal.mapper;

import java.time.LocalDateTime;
import java.util.List;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.jaxon.smart_gym.agent.internal.entity.AgentRunTask;

@Mapper
public interface AgentRunTaskMapper extends BaseMapper<AgentRunTask> {

    @Insert("""
            INSERT INTO agent_run_task (
                run_id,
                user_id,
                request_json,
                trace_id,
                state,
                attempt_count,
                available_at,
                created_at,
                updated_at
            )
            VALUES (
                #{runId},
                #{userId},
                #{requestJson},
                #{traceId},
                'READY',
                0,
                TIMESTAMPADD(SECOND, 2, UTC_TIMESTAMP(3)),
                UTC_TIMESTAMP(3),
                UTC_TIMESTAMP(3)
            )
            """)
    int insertReady(
            @Param("runId") String runId,
            @Param("userId") Long userId,
            @Param("requestJson") String requestJson,
            @Param("traceId") String traceId);

    @Select("""
            SELECT *
            FROM agent_run_task
            WHERE state = 'READY'
              AND available_at <= UTC_TIMESTAMP(3)
            ORDER BY available_at, created_at, run_id
            LIMIT #{limit}
            """)
    List<AgentRunTask> selectReady(
            @Param("limit") int limit);

    @Update("""
            UPDATE agent_run_task
            SET state = 'RUNNING',
                execution_token = #{token},
                attempt_count = attempt_count + 1,
                claimed_at = UTC_TIMESTAMP(3),
                heartbeat_at = UTC_TIMESTAMP(3),
                lease_until = TIMESTAMPADD(
                    SECOND,
                    #{leaseSeconds},
                    UTC_TIMESTAMP(3)
                ),
                updated_at = UTC_TIMESTAMP(3)
            WHERE run_id = #{runId}
              AND state = 'READY'
            """)
    int claim(
            @Param("runId") String runId,
            @Param("token") String token,
            @Param("leaseSeconds") int leaseSeconds);

    @Select("""
            SELECT *
            FROM agent_run_task
            WHERE run_id = #{runId}
            FOR UPDATE
            """)
    AgentRunTask selectForUpdate(
            @Param("runId") String runId);

    @Select("SELECT UTC_TIMESTAMP(3)")
    LocalDateTime databaseNow();

    @Update("""
            UPDATE agent_run_task
            SET heartbeat_at = UTC_TIMESTAMP(3),
                lease_until = TIMESTAMPADD(
                    SECOND,
                    #{leaseSeconds},
                    UTC_TIMESTAMP(3)
                ),
                updated_at = UTC_TIMESTAMP(3)
            WHERE run_id = #{runId}
              AND user_id = #{userId}
              AND state = 'RUNNING'
              AND execution_token = #{token}
              AND lease_until > UTC_TIMESTAMP(3)
            """)
    int heartbeat(
            @Param("runId") String runId,
            @Param("userId") Long userId,
            @Param("token") String token,
            @Param("leaseSeconds") int leaseSeconds);

    @Update("""
            UPDATE agent_run_task
            SET state = #{state},
                lease_until = NULL,
                completed_at = UTC_TIMESTAMP(3),
                updated_at = UTC_TIMESTAMP(3)
            WHERE run_id = #{runId}
              AND user_id = #{userId}
              AND state = 'RUNNING'
              AND execution_token = #{token}
            """)
    int finish(
            @Param("runId") String runId,
            @Param("userId") Long userId,
            @Param("token") String token,
            @Param("state") String state);

    @Select("""
            SELECT run_id
            FROM agent_run_task
            WHERE state = 'RUNNING'
              AND lease_until <= UTC_TIMESTAMP(3)
            ORDER BY lease_until, run_id
            LIMIT #{limit}
            """)
    List<String> selectExpired(
            @Param("limit") int limit);
}
