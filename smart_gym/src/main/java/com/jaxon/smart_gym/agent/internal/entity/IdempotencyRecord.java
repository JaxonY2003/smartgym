package com.jaxon.smart_gym.agent.internal.entity;

import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.TableName;
import com.jaxon.smart_gym.common.entity.BaseEntity;

import lombok.Getter;
import lombok.Setter;

@TableName("idempotency_record")
@Getter
@Setter
public class IdempotencyRecord extends BaseEntity {

    private Long userId;

    private String idempotencyKey;

    private String requestPath;

    private String requestHash;

    private String status;

    private Integer responseStatus;

    private String responseBodyJson;

    private LocalDateTime expiresAt;
}
