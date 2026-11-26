package com.jaxon.smart_gym.admin.internal.dto.response;

import java.util.List;

public record AdminRunDetailResponse(
        AdminRunResponse run,
        List<AdminRunStepResponse> steps,
        List<AdminToolCallResponse> toolCalls,
        PromptVersion promptVersion) {

    public record PromptVersion(String name, String version) {
    }
}
