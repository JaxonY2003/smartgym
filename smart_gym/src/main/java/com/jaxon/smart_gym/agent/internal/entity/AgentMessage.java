package com.jaxon.smart_gym.agent.internal.entity;

import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Getter;
import lombok.Setter;

@Getter 
@Setter 
@TableName("agent_message")
public class AgentMessage {
    
    @TableId(type = IdType.INPUT)
    private String id;

    private String conversationId;

    private String runId;

    private Integer sequenceNo;

    private String role;

    private String content;

    private String contentJson;

    private String clientMessageId;

    private LocalDateTime createdAt;

    private String requestHash;
}
