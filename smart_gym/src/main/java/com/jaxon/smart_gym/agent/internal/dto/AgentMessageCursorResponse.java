package com.jaxon.smart_gym.agent.internal.dto;

import java.util.List;

public record AgentMessageCursorResponse(
        List<AgentMessageResponse> items,
        boolean hasMore,
        Integer nextBeforeSequenceNo) {
    public AgentMessageCursorResponse {
        items = List.copyOf(items);
    }

}
