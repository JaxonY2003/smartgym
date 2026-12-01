package com.jaxon.smart_gym.agent.internal.service;

import java.time.LocalDate;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementPatch;
import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementPatch.Field;
import com.jaxon.smart_gym.agent.internal.model.WorkoutTaskState;
import com.jaxon.smart_gym.agent.internal.model.WorkoutTaskState.Action;
import com.jaxon.smart_gym.agent.internal.model.WorkoutTaskState.Context;
import com.jaxon.smart_gym.agent.internal.model.WorkoutTaskState.FieldSource;

public final class WorkoutTaskStatePolicy {

    private WorkoutTaskStatePolicy() {
    }

    public record Accumulated(
            String taskId,
            WorkoutRequirementPatch explicit,
            Map<Field, FieldSource> sources) {
    }

    public static Accumulated accumulate(
            Context context,
            Action action,
            WorkoutRequirementPatch current,
            LocalDate referenceDate) {

        WorkoutTaskState loaded = context.previous();

        WorkoutTaskState previous = action == Action.RESTART
                || (loaded != null && loaded.revisionTask() != null)
                        ? null
                        : loaded;

        WorkoutRequirementPatch older = previous == null
                ? WorkoutTaskState.emptyPatch()
                : previous.explicit();

        Set<Field> unresolved = EnumSet.noneOf(Field.class);
        unresolved.addAll(older.unresolvedFields());

        Map<Field, FieldSource> sources = new EnumMap<>(Field.class);

        if (previous != null) {
            sources.putAll(previous.sources());
        }

        FieldSource currentSource = new FieldSource(
                context.runId(),
                context.requestSequenceNo(),
                referenceDate);

        for (Field field : Field.values()) {
            boolean currentUnresolved = current.unresolvedFields().contains(field);

            boolean currentHasValue = WorkoutTaskState.value(current, field) != null;

            if (currentUnresolved || currentHasValue) {
                unresolved.remove(field);

                if (currentUnresolved) {
                    unresolved.add(field);
                }

                sources.put(field, currentSource);
            }
        }

        Integer days = choose(
                Field.TRAINING_DAYS_PER_WEEK,
                current.trainingDaysPerWeek(),
                older.trainingDaysPerWeek(),
                current);

        /*
         * 旧条件：每周五天。
         * 当前：改成周一、三、五。
         *
         * 当前只明确指定星期，没有另行指定天数：
         * 删除旧天数，让原 Resolver 根据星期数量推导。
         */
        if (current.trainingWeekdays() != null
                && !current.trainingWeekdays().isEmpty()
                && current.trainingDaysPerWeek() == null
                && !current.unresolvedFields().contains(
                        Field.TRAINING_DAYS_PER_WEEK)) {

            days = null;
            unresolved.remove(Field.TRAINING_DAYS_PER_WEEK);
            sources.remove(Field.TRAINING_DAYS_PER_WEEK);
        }

        WorkoutRequirementPatch explicit = new WorkoutRequirementPatch(
                choose(
                        Field.GOAL,
                        current.goal(),
                        older.goal(),
                        current),
                choose(
                        Field.DURATION_WEEKS,
                        current.durationWeeks(),
                        older.durationWeeks(),
                        current),
                days,
                choose(
                        Field.MAX_SESSION_MINUTES,
                        current.maxSessionMinutes(),
                        older.maxSessionMinutes(),
                        current),
                choose(
                        Field.STARTS_ON,
                        current.startsOnText(),
                        older.startsOnText(),
                        current),
                choose(
                        Field.TRAINING_WEEKDAYS,
                        current.trainingWeekdays(),
                        older.trainingWeekdays(),
                        current),
                choose(
                        Field.EQUIPMENT_SCOPE,
                        current.equipmentPreference(),
                        older.equipmentPreference(),
                        current),
                List.copyOf(unresolved));

        String taskId = previous == null
                ? "wt_" + UUID.randomUUID()
                : previous.taskId();

        return new Accumulated(
                taskId,
                WorkoutTaskState.copyPatch(explicit),
                Map.copyOf(sources));
    }

    private static <T> T choose(
            Field field,
            T currentValue,
            T olderValue,
            WorkoutRequirementPatch current) {

        // 本轮明确表达了歧义，不能偷偷沿用旧值。
        if (current.unresolvedFields().contains(field)) {
            return null;
        }

        return currentValue != null
                ? currentValue
                : olderValue;
    }
}