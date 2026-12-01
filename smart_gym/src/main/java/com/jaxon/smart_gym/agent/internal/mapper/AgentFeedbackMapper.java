package com.jaxon.smart_gym.agent.internal.mapper;

import org.apache.ibatis.annotations.Mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.jaxon.smart_gym.agent.internal.entity.AgentFeedback;

@Mapper
public interface AgentFeedbackMapper extends BaseMapper<AgentFeedback> {
}
