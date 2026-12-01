package com.jaxon.smart_gym.agent.internal.domain;

import java.time.OffsetDateTime;
import com.jaxon.smart_gym.agent.internal.dto.SendMessageRequest.WorkoutRevisionRef;

public record AgentConversationResponse(
        String id,
        String title,
        String status,
        OffsetDateTime lastMessageAt,
        OffsetDateTime createAt,
        OffsetDateTime updateAt,
        WorkoutRevisionRef workoutRevision) {

    public AgentConversationResponse(String id, String title, String status,
            OffsetDateTime lastMessageAt, OffsetDateTime createAt, OffsetDateTime updateAt) {
        this(id, title, status, lastMessageAt, createAt, updateAt, null);
    }

}
