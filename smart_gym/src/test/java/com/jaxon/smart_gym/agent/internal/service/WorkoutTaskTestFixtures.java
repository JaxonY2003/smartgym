package com.jaxon.smart_gym.agent.internal.service;

import java.time.LocalDate;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;
import com.jaxon.smart_gym.agent.internal.model.*;
import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementPatch.*;

/** 合成数据；不读取开发用户，不连接外部模型。 */
public final class WorkoutTaskTestFixtures {
    public static final long USER = 98901L;
    public static final LocalDate DATE = LocalDate.of(2026, 11, 23);
    private WorkoutTaskTestFixtures() {}

    @SuppressWarnings("unchecked")
    public static WorkoutRequirementPatch patch(Map<Field, Object> values, Field... unresolved) {
        return new WorkoutRequirementPatch((String) values.get(Field.GOAL),
                (Integer) values.get(Field.DURATION_WEEKS), (Integer) values.get(Field.TRAINING_DAYS_PER_WEEK),
                (Integer) values.get(Field.MAX_SESSION_MINUTES), (String) values.get(Field.STARTS_ON),
                (List<Integer>) values.get(Field.TRAINING_WEEKDAYS),
                (EquipmentPreference) values.get(Field.EQUIPMENT_SCOPE), List.of(unresolved));
    }
    public static WorkoutRequirementPatch fullPatch() {
        return patch(Map.of(Field.GOAL, "FAT_LOSS", Field.DURATION_WEEKS, 4,
                Field.TRAINING_DAYS_PER_WEEK, 3, Field.MAX_SESSION_MINUTES, 30,
                Field.STARTS_ON, DATE.plusDays(2).toString(), Field.TRAINING_WEEKDAYS, List.of(1, 3, 5),
                Field.EQUIPMENT_SCOPE, EquipmentPreference.BODYWEIGHT_ONLY));
    }
    public static WorkoutTaskState state(WorkoutRequirementPatch patch) {
        return state(patch, List.of(), null);
    }
    public static WorkoutTaskState state(WorkoutRequirementPatch patch, List<String> missing, String question) {
        Map<Field, WorkoutTaskState.FieldSource> sources = new EnumMap<>(Field.class);
        for (Field field : Field.values()) {
            if (WorkoutTaskState.value(patch, field) != null || patch.unresolvedFields().contains(field)) {
                sources.put(field, new WorkoutTaskState.FieldSource("run_previous", 1, DATE));
            }
        }
        return new WorkoutTaskState(1, "wt_test", missing.isEmpty() ? WorkoutTaskState.Phase.READY
                : WorkoutTaskState.Phase.COLLECTING, patch, sources, missing, question);
    }
    public static WorkoutTaskState.Context context(WorkoutTaskState previous) {
        return new WorkoutTaskState.Context(USER, "conv_test", "run_current", "msg_request", 10,
                previous == null ? 0 : 1, previous);
    }
    public static HealthCoachContext profile() { return profile(USER, DATE); }
    public static HealthCoachContext profile(long userId, LocalDate date) {
        return new HealthCoachContext(userId, date, "Asia/Shanghai", null, null, null, null,
                "BEGINNER", 5, 60, List.of("MUSCLE_GAIN"), List.of(), true, List.of(), List.of());
    }
    /** 旧编排测试的 Resolver 替身返回；真实合并与持久化由新专项覆盖。 */
    public static WorkoutTaskState.Turn turn(WorkoutTaskState.Context context, WorkoutRequirementResolution resolution) {
        var next = state(WorkoutTaskState.emptyPatch(), resolution.missingFields(), resolution.clarificationQuestion());
        return new WorkoutTaskState.Turn(resolution, new WorkoutTaskState.Update(context, next));
    }
}
