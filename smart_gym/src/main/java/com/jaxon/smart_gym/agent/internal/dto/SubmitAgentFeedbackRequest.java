package com.jaxon.smart_gym.agent.internal.dto;

import java.math.BigDecimal;
import java.util.List;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** 使用小数精度校验，避免 JSON 小数被反序列化为 Integer 时静默截断。 */
public record SubmitAgentFeedbackRequest(
        @NotBlank @Size(max = 64) String messageId,
        @NotNull @Min(1) @Max(5) @Digits(integer = 1, fraction = 0) BigDecimal rating,
        @Size(max = 10) List<@NotBlank @Size(max = 32) String> tags,
        @Size(max = 200) String comment) {
}
