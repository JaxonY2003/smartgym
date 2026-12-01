package com.jaxon.smart_gym.agent.internal.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record SendMessageRequest(
        @NotBlank(message = "消息内容不能为空") @Size(max = 10000, message = "消息内容不能超过 10000 个字符") String content,

        @NotBlank(message = "clientMessageId 不能为空") @Size(max = 128, message = "clientMessageId 不能超过 128 个字符") String clientMessageId,

        @Valid MessageContext context) {

    public SendMessageRequest {
        content = content == null ? null : content.trim();
        clientMessageId = clientMessageId == null ? null : clientMessageId.trim();
    }

    public record MessageContext(
            @NotNull(message = "日期不能为空") String date,
            @NotBlank(message = "时区不能为空") String timezone,
            @Valid WorkoutAdjustmentRef workoutAdjustment,
            @Valid WorkoutRevisionRef workoutRevision) {

        public MessageContext(String date, String timezone) {
            this(date, timezone, null, null);
        }

        // 兼容原来的训练反馈调整调用。
        public MessageContext(
                String date,
                String timezone,
                WorkoutAdjustmentRef workoutAdjustment) {
            this(date, timezone, workoutAdjustment, null);
        }

        @jakarta.validation.constraints.AssertTrue(message = "训练反馈调整和计划修订不能同时提交")
        public boolean isSingleWorkoutOperation() {
            return workoutAdjustment == null || workoutRevision == null;
        }
    }

    public record WorkoutAdjustmentRef(
            @NotNull @Positive Long sessionId,
            @NotNull @Positive Long feedbackId) {
    }

    public record WorkoutRevisionRef(
            @NotNull @Positive Long planId,

            @NotNull @Positive Integer planVersion) {
    }

}
