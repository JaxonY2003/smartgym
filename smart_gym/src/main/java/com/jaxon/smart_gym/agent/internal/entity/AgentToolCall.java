package com.jaxon.smart_gym.agent.internal.entity;

import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("agent_tool_call")
public class AgentToolCall {
    @TableId(type = IdType.AUTO)
    private Long id;

    private String runId;

    private String toolCallId;

    private String toolName;

    private String requestJson;

    private String responseJson;

    private String status;

    private Integer durationMs;

    private String errorMessage;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
