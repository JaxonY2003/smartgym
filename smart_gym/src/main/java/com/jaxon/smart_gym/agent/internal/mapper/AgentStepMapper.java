package com.jaxon.smart_gym.agent.internal.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.jaxon.smart_gym.agent.internal.entity.AgentStep;

@Mapper 
public interface AgentStepMapper extends BaseMapper<AgentStep>{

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
