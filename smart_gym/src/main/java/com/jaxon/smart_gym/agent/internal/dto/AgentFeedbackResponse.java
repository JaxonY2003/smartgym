package com.jaxon.smart_gym.agent.internal.dto;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;

import com.jaxon.smart_gym.agent.internal.entity.AgentFeedback;

import tools.jackson.databind.json.JsonMapper;

public record AgentFeedbackResponse(
        String messageId,
        Integer rating,
        List<String> tags,
        String comment,
        OffsetDateTime createdAt) {

    public AgentFeedbackResponse {
        tags = List.copyOf(tags);
    }

    public static AgentFeedbackResponse from(AgentFeedback feedback, JsonMapper json) {
        List<String> tags = feedback.getTagsJson() == null
                ? List.of()
                : Arrays.asList(json.readValue(feedback.getTagsJson(), String[].class));
        return new AgentFeedbackResponse(
                feedback.getMessageId(), feedback.getRating(), tags, feedback.getComment(),
                feedback.getCreatedAt().atOffset(ZoneOffset.UTC));
    }
}
