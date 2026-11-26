package com.jaxon.smart_gym.agent.internal.domain;

import jakarta.validation.constraints.Size;

public record CreateConversationRequest(
        @Size(max = 255, message = "会话标题不能超过 255 个字符") String title) {

    public CreateConversationRequest {
        if (title != null) {
            title = title.trim();
        }

        if (title != null && title.isBlank()) {
            title = null;
        }
    }

    public String normalizedTitle() {
        return title == null ? "新的咨询" : title;
    }
}
