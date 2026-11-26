package com.jaxon.smart_gym.agent.internal.dto;

import com.jaxon.smart_gym.agent.internal.domain.AgentDraftType;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record ConfirmRunRequest(
        @NotNull(message = "accepted 不能为空") Boolean accepted,
        @NotNull(message = "draftType 不能为空") AgentDraftType draftType,
        @Size(max = 1000, message = "确认说明不能超过 1000 个字符") String comment) {

}
