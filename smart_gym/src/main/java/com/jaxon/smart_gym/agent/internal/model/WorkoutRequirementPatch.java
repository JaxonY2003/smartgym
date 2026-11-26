package com.jaxon.smart_gym.agent.internal.model;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 从用户表达中提取出的参数。
 *
 * null：没有提供该值。
 * unresolvedFields：用户提到了该参数，但无法明确确定。
 */
public record WorkoutRequirementPatch(
        @Schema(nullable = true, allowableValues = {
                "MUSCLE_GAIN",
                "FAT_LOSS",
                "BODY_SHAPING",
                "MAINTENANCE"
        }) String goal,

        @Schema(nullable = true) Integer durationWeeks,

        @Schema(nullable = true) Integer trainingDaysPerWeek,

        @Schema(nullable = true) Integer maxSessionMinutes,

        @Schema(nullable = true) String startsOnText,

        @Schema(nullable = true) List<Integer> trainingWeekdays,

        @Schema(nullable = true, description = "本次允许的器械范围；没有偏好也属于明确条件")
        EquipmentPreference equipmentPreference,

        List<Field> unresolvedFields) {

    public enum EquipmentPreference {
        BODYWEIGHT_ONLY,
        PROFILE,
        ANY_AVAILABLE
    }

    public enum Field {
        GOAL("goal"),
        DURATION_WEEKS("durationWeeks"),
        TRAINING_DAYS_PER_WEEK("trainingDaysPerWeek"),
        MAX_SESSION_MINUTES("maxSessionMinutes"),
        STARTS_ON("startsOn"),
        TRAINING_WEEKDAYS("trainingWeekdays"),
        EQUIPMENT_SCOPE("equipmentScope");

        private final String key;

        Field(String key) {
            this.key = key;
        }

        public String key() {
            return key;
        }
    }

}
