package com.jaxon.smart_gym.agent.internal.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface AgentConfirmationAuditMapper {

    @Insert("""
            INSERT INTO audit_log (
                user_id,
                actor_type,
                action,
                resource_type,
                resource_id,
                request_id,
                run_id,
                detail_json
            )
            VALUES (
                #{userId},
                #{actorType},
                #{action},
                'AGENT_RUN',
                #{runId},
                #{requestId},
                #{runId},
                #{detailJson}
            )
            """)
    int insertDecision(
            @Param("userId") Long userId,
            @Param("actorType") String actorType,
            @Param("action") String action,
            @Param("runId") String runId,
            @Param("requestId") String requestId,
            @Param("detailJson") String detailJson);
}
