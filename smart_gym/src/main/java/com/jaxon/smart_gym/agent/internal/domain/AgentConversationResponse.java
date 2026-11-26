package com.jaxon.smart_gym.agent.internal.domain;

import java.time.OffsetDateTime;

public record AgentConversationResponse(
        String id,
        String title,
        String status,
        OffsetDateTime lastMessageAt,
        OffsetDateTime createAt,
        OffsetDateTime updateAt) {

}
