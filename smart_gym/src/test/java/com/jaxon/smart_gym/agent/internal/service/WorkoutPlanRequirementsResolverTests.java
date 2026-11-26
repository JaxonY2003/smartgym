package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements.EquipmentScope;
import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementExtraction;
import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementPatch;
import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementPatch.Field;
import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementPatch.EquipmentPreference;
import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementResolution;

class WorkoutPlanRequirementsResolverTests {

    private static final LocalDate TARGET_DATE = LocalDate.of(2026, 11, 11);

    // 直接检查包内可见的合并规则，不调用模型或 Prompt Builder。
    private final WorkoutPlanRequirementsResolver resolver = new WorkoutPlanRequirementsResolver(null, null);

    @Test
    void absentCurrentAndHistoryFieldsUseProfileAndDocumentedDefaults() {
        var result = merge(emptyPatch(), emptyPatch(), context());

        assertReady(result, new WorkoutPlanRequirements("MUSCLE_GAIN", TARGET_DATE,
                LocalDate.of(2026, 12, 8), 4, 5, 45, List.of(), EquipmentScope.BODYWEIGHT_ONLY));
        assertEquals(List.of("未指定计划周期，暂按 4 周安排。", "未指定开始日期，按本次日期 2026-11-11 开始。"),
                result.assumptions());
    }

    @Test
    void partialCurrentAndHistoryFieldsMergeWithProfileAndDefaults() {
        var current = patch(null, null, 3, null, null, null, null);
        var history = patch(null, 8, null, null, null, null, null);
        var result = merge(current, history, context());

        assertReady(result, new WorkoutPlanRequirements("MUSCLE_GAIN", TARGET_DATE,
                TARGET_DATE.plusWeeks(8).minusDays(1), 8, 3, 45, List.of(), EquipmentScope.BODYWEIGHT_ONLY));
        assertEquals(List.of("未指定开始日期，按本次日期 2026-11-11 开始。"), result.assumptions());
    }

    @Test
    void currentWeekdaysOverrideOlderProfileDayCount() {
        var current = patch(null, null, null, null, null, List.of(5, 1, 3), null);
        var result = merge(current, emptyPatch(), context());

        assertTrue(result.ready());
        assertEquals(3, result.requirements().trainingDaysPerWeek());
        assertEquals(List.of(1, 3, 5), result.requirements().trainingWeekdays());
    }

    @Test
    void explicitHistoryOverridesProfileAndDefaultsIncludingProfileEquipmentPreference() {
        var result = merge(emptyPatch(), completeHistory(), context());

        assertReady(result, new WorkoutPlanRequirements("FAT_LOSS", LocalDate.of(2026, 11, 16),
                LocalDate.of(2027, 1, 10), 8, 3, 30, List.of(1, 3, 5), EquipmentScope.PROFILE));
        assertTrue(result.assumptions().isEmpty());
    }

    @Test
    void explicitCurrentValuesOverrideHistory() {
        var current = patch("BODY_SHAPING", 2, 2, 20, "2026-11-12", List.of(2, 4), true);
        var result = merge(current, completeHistory(), context());

        assertReady(result, new WorkoutPlanRequirements("BODY_SHAPING", LocalDate.of(2026, 11, 12),
                LocalDate.of(2026, 11, 25), 2, 2, 20, List.of(2, 4), EquipmentScope.BODYWEIGHT_ONLY));
    }

    @ParameterizedTest
    @EnumSource(Field.class)
    void currentAmbiguityBlocksHistoryProfileAndDefaultFallback(Field field) {
        var current = new WorkoutRequirementPatch(null, null, null, null, null, null, null, List.of(field));
        var result = merge(current, completeHistory(), context());

        assertClarification(result, field.key());
    }

    @ParameterizedTest
    @EnumSource(Field.class)
    void historicalAmbiguityBlocksProfileAndDefaultFallback(Field field) {
        var history = completeHistory();
        var ambiguousHistory = new WorkoutRequirementPatch(
                field == Field.GOAL ? null : history.goal(),
                field == Field.DURATION_WEEKS ? null : history.durationWeeks(),
                field == Field.TRAINING_DAYS_PER_WEEK ? null : history.trainingDaysPerWeek(),
                field == Field.MAX_SESSION_MINUTES ? null : history.maxSessionMinutes(),
                field == Field.STARTS_ON ? null : history.startsOnText(),
                field == Field.TRAINING_WEEKDAYS ? null : history.trainingWeekdays(),
                field == Field.EQUIPMENT_SCOPE ? null : history.equipmentPreference(), List.of(field));
        var result = merge(emptyPatch(), ambiguousHistory, context());

        assertClarification(result, field.key());
    }

    @Test
    void explicitCurrentValuesResolveHistoricalAmbiguity() {
        var history = new WorkoutRequirementPatch(null, null, null, null, null, null, null, List.of(Field.values()));
        var result = merge(completeHistory(), history, context());

        assertTrue(result.ready());
        assertEquals("FAT_LOSS", result.requirements().goal());
        assertEquals(8, result.requirements().durationWeeks());
        assertEquals(3, result.requirements().trainingDaysPerWeek());
        assertEquals(30, result.requirements().maxSessionMinutes());
        assertEquals(LocalDate.of(2026, 11, 16), result.requirements().startsOn());
        assertEquals(List.of(1, 3, 5), result.requirements().trainingWeekdays());
        assertEquals(EquipmentScope.PROFILE, result.requirements().equipmentScope());
    }

    @Test
    void missingCriticalProfileValuesStillRequireClarification() {
        var result = merge(emptyPatch(), emptyPatch(), context(null, null, List.of(), true));

        assertClarification(result, "goal", "trainingDaysPerWeek", "maxSessionMinutes");
    }

    @Test
    void multipleProfileGoalsRequireChoosingAPrimaryGoal() {
        var result = merge(emptyPatch(), emptyPatch(), context(5, 45, List.of("MUSCLE_GAIN", "FAT_LOSS"), true));

        assertClarification(result, "goal");
    }

    @Test
    void invalidExplicitDayCountDoesNotFallBackToValidProfile() {
        var result = merge(patch(null, null, 0, null, null, null, null), emptyPatch(), context());

        assertClarification(result, "trainingDaysPerWeek");
    }

    @Test
    void unknownEquipmentRequiresClarificationButExplicitBodyweightResolvesIt() {
        var context = context(5, 45, List.of("MUSCLE_GAIN"), false);
        assertClarification(merge(emptyPatch(), emptyPatch(), context), "equipmentScope");

        var result = merge(patch(null, null, null, null, null, null, true), emptyPatch(), context);
        assertTrue(result.ready());
        assertEquals(EquipmentScope.BODYWEIGHT_ONLY, result.requirements().equipmentScope());
        assertFalse(context.equipmentConfigured());
    }

    @Test
    void historicalRelativeDateRequiresClarification() {
        var result = merge(emptyPatch(), patch(null, null, null, null, "明天", null, null), context());

        assertClarification(result, "startsOn");
    }

    @Test
    void currentRelativeDateOverridesHistoricalDateAmbiguity() {
        var history = new WorkoutRequirementPatch(null, null, null, null, null, null, null, List.of(Field.STARTS_ON));
        var result = merge(patch(null, null, null, null, "明天", null, null), history, context());

        assertTrue(result.ready());
        assertEquals(TARGET_DATE.plusDays(1), result.requirements().startsOn());
        assertEquals(TARGET_DATE.plusDays(1).plusWeeks(4).minusDays(1), result.requirements().endsOn());
    }

    @Test
    void flexiblePreferenceAllowsBothBodyweightAndConfiguredEquipment() {
        var context = new HealthCoachContext(7L, TARGET_DATE, "Asia/Shanghai", null, null, null, null,
                "BEGINNER", 3, 45, List.of("FAT_LOSS"), List.of(), true,
                List.of(new HealthCoachContext.EquipmentSnapshot(2L, "哑铃", 2)), List.of());
        var result = merge(equipmentPatch(EquipmentPreference.ANY_AVAILABLE), emptyPatch(), context);

        assertTrue(result.ready());
        assertEquals(EquipmentScope.PROFILE, result.requirements().equipmentScope());
        assertTrue(result.assumptions().stream().anyMatch(value -> value.contains("徒手动作和已保存器械")));
    }

    @Test
    void flexiblePreferenceWithoutConfigurationUsesPermittedBodyweightAndExplainsChoice() {
        var result = merge(equipmentPatch(EquipmentPreference.ANY_AVAILABLE), emptyPatch(),
                context(3, 45, List.of("FAT_LOSS"), false));

        assertTrue(result.ready());
        assertEquals(EquipmentScope.BODYWEIGHT_ONLY, result.requirements().equipmentScope());
        assertTrue(result.assumptions().stream().anyMatch(value -> value.contains("尚未保存器械配置")));
    }

    @Test
    void flexiblePreferenceWithSavedEmptyConfigurationUsesBodyweight() {
        var result = merge(equipmentPatch(EquipmentPreference.ANY_AVAILABLE), emptyPatch(), context());

        assertTrue(result.ready());
        assertEquals(EquipmentScope.BODYWEIGHT_ONLY, result.requirements().equipmentScope());
        assertTrue(result.assumptions().stream().anyMatch(value -> value.contains("保存的是徒手配置")));
    }

    @Test
    void explicitProfilePreferenceWithoutConfigurationStillNeedsActualEquipment() {
        var result = merge(equipmentPatch(EquipmentPreference.PROFILE), emptyPatch(),
                context(3, 45, List.of("FAT_LOSS"), false));

        assertClarification(result, "equipmentScope");
        assertTrue(result.clarificationQuestion().contains("填写器械和数量"));
        assertTrue(result.clarificationQuestion().contains("目前还没有保存器械配置"));
    }

    @Test
    void flexibleCurrentPreferenceResolvesHistoricalEquipmentAmbiguity() {
        var ambiguousHistory = new WorkoutRequirementPatch(null, null, null, null, null, null,
                null, List.of(Field.EQUIPMENT_SCOPE));
        var result = merge(equipmentPatch(EquipmentPreference.ANY_AVAILABLE), ambiguousHistory, context());

        assertTrue(result.ready());
    }

    @Test
    void historicalFlexiblePreferenceRemainsValidUntilUserOverridesIt() {
        var result = merge(emptyPatch(), equipmentPatch(EquipmentPreference.ANY_AVAILABLE),
                context(3, 45, List.of("FAT_LOSS"), false));

        assertTrue(result.ready());
        assertEquals(EquipmentScope.BODYWEIGHT_ONLY, result.requirements().equipmentScope());
    }

    @Test
    void currentRestrictionCannotBeErasedByHistoricalFlexibilityOrProfile() {
        var current = new WorkoutRequirementPatch(null, null, null, null, null, null,
                null, List.of(Field.EQUIPMENT_SCOPE));
        var result = merge(current, equipmentPatch(EquipmentPreference.ANY_AVAILABLE), context());

        assertClarification(result, "equipmentScope");
    }

    @Test
    void absentPreferenceWithoutConfigurationAsksAnAnswerableQuestion() {
        var result = merge(emptyPatch(), emptyPatch(), context(3, 45, List.of("FAT_LOSS"), false));

        assertClarification(result, "equipmentScope");
        assertTrue(result.clarificationQuestion().contains("回复“只做徒手”或“都可以”"));
    }

    @Test
    void explicitPreferenceAndAmbiguityAreStillInvalidModelOutput() {
        var current = new WorkoutRequirementPatch(null, null, null, null, null, null,
                EquipmentPreference.ANY_AVAILABLE, List.of(Field.EQUIPMENT_SCOPE));
        var error = assertThrows(com.jaxon.smart_gym.common.exception.BusinessException.class,
                () -> merge(current, emptyPatch(), context()));

        assertEquals("AGENT_OUTPUT_INVALID", error.getCode());
    }

    private static WorkoutRequirementPatch equipmentPatch(EquipmentPreference preference) {
        return new WorkoutRequirementPatch(null, null, null, null, null, null, preference, List.of());
    }

    private WorkoutRequirementResolution merge(WorkoutRequirementPatch current,
            WorkoutRequirementPatch history, HealthCoachContext context) {
        return resolver.merge(new WorkoutRequirementExtraction(current, history), context);
    }

    private static void assertReady(WorkoutRequirementResolution result, WorkoutPlanRequirements expected) {
        assertTrue(result.ready(), () -> "意外要求澄清：" + result.missingFields());
        assertEquals(expected, result.requirements());
        assertTrue(result.missingFields().isEmpty());
        assertNull(result.clarificationQuestion());
    }

    private static void assertClarification(WorkoutRequirementResolution result, String... missingFields) {
        assertFalse(result.ready());
        assertNull(result.requirements());
        assertEquals(List.of(missingFields), result.missingFields());
        assertNotNull(result.clarificationQuestion());
        assertFalse(result.clarificationQuestion().isBlank());
    }

    private static HealthCoachContext context() {
        return context(5, 45, List.of("MUSCLE_GAIN"), true);
    }

    private static HealthCoachContext context(Integer days, Integer minutes, List<String> goals, boolean configured) {
        return new HealthCoachContext(7L, TARGET_DATE, "Asia/Shanghai", null, null, null, null,
                "BEGINNER", days, minutes, goals, List.of(), configured, List.of(), List.of());
    }

    private static WorkoutRequirementPatch emptyPatch() {
        return patch(null, null, null, null, null, null, null);
    }

    private static WorkoutRequirementPatch completeHistory() {
        return patch("FAT_LOSS", 8, 3, 30, "2026-11-16", List.of(1, 3, 5), false);
    }

    private static WorkoutRequirementPatch patch(String goal, Integer weeks, Integer days, Integer minutes,
            String startsOn, List<Integer> weekdays, Boolean bodyweightOnly) {
        return new WorkoutRequirementPatch(goal, weeks, days, minutes, startsOn, weekdays,
                bodyweightOnly == null ? null : bodyweightOnly
                        ? EquipmentPreference.BODYWEIGHT_ONLY : EquipmentPreference.PROFILE,
                List.of());
    }
}
