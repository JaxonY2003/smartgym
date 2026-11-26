package com.jaxon.smart_gym.agent.internal.entity;

import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Getter;
import lombok.Setter;

@Getter 
@Setter 
@TableName("agent_run")
public class AgentRun {
    
    @TableId(type = IdType.INPUT)
    private String id;

    private String conversationId;

    private Long userId;

    private String requestMessageId;

    private String intent;

    private String status;

    private String draftType;

    private String draftJson;

    private String knowledgeSourcesJson;

    private LocalDateTime draftExpiresAt;

    private String confirmationStatus;

    private String modelName;

    private Long promptVersionId;

    private Integer inputTokens;

    private Integer outputTokens;

    private Integer firstTokenMs;

    private Integer totalDurationMs;

    private String errorCode;

    private String errorMessage;

    private LocalDateTime createdAt;

    private LocalDateTime completedAt;

    private LocalDateTime updatedAt;
}
