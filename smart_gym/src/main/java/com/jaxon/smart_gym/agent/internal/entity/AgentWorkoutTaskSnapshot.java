package com.jaxon.smart_gym.agent.internal.entity;

import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("agent_workout_task_snapshot")
public class AgentWorkoutTaskSnapshot {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;
    private String conversationId;

    private String sourceRunId;
    private String sourceRequestMessageId;
    private Integer sourceRequestSequenceNo;

    private String publishedMessageId;
    private Integer publishedSequenceNo;

    private Long stateVersion;
    private String stateJson;

    private LocalDateTime createdAt;
}