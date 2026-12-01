package com.jaxon.smart_gym.agent.internal.entity;

import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Getter;
import lombok.Setter;

@Getter 
@Setter 
@TableName("agent_conversation") 
public class AgentConversation {

    @TableId(type = IdType.INPUT)
    private String id;

    private Long userId;

    private String title;

    private String status;

    private LocalDateTime lastMessageAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    private Integer lastMessageSequence;

    private Long workoutRevisionDismissedVersion;
    
}
