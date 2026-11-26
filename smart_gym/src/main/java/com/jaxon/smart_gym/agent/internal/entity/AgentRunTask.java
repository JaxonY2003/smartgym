package com.jaxon.smart_gym.agent.internal.entity;

import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("agent_run_task")
public class AgentRunTask {
    @TableId(type = IdType.INPUT)
    private String runId;

    private Long userId;

    private String requestJson;

    private String traceId;

    private String state;

    private String executionToken;

    private Integer attemptCount;

    private LocalDateTime availableAt;

    private LocalDateTime claimedAt;

    private LocalDateTime heartbeatAt;

    private LocalDateTime leaseUntil;

    private LocalDateTime completedAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
