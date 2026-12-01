package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.jaxon.smart_gym.agent.internal.dto.SendMessageRequest.WorkoutRevisionRef;
import com.jaxon.smart_gym.agent.internal.gateway.AgentModelGateway;
import com.jaxon.smart_gym.agent.internal.entity.AgentStep;
import com.jaxon.smart_gym.agent.internal.mapper.AgentStepMapper;
import com.jaxon.smart_gym.agent.internal.model.*;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.workout.internal.dto.response.WorkoutPlanResponse;
import com.jaxon.smart_gym.workout.internal.dto.response.WorkoutPlanResponse.*;
import com.jaxon.smart_gym.workout.internal.entity.WorkoutPlan;
import com.jaxon.smart_gym.workout.internal.mapper.WorkoutPlanMapper;
import com.jaxon.smart_gym.workout.internal.service.WorkoutService;

import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import tools.jackson.databind.json.JsonMapper;

/** 真实计划复制/校验和需求合并；模型、目录及持久化使用本地替身。 */
class WorkoutPlanRevisionTests {
    private final WorkoutService workouts = mock(WorkoutService.class);
    private final WorkoutPlanMapper plans = mock(WorkoutPlanMapper.class);
    private final AgentModelGateway gateway = mock(AgentModelGateway.class);
    private final AgentStepMapper steps = mock(AgentStepMapper.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private ValidatorFactory factory;
    private WorkoutPlanRevisionService service;
    private WorkoutRevisionResolver resolver;

    @BeforeEach void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        service = new WorkoutPlanRevisionService(workouts, plans,
                new WorkoutPlanDraftValidator(factory.getValidator()), mock(WorkoutExerciseCandidateLoader.class), steps, json);
        resolver = new WorkoutRevisionResolver(gateway, JsonMapper.builder().build(), service);
        when(workouts.getPlan(7L, 101L)).thenReturn(plan("ACTIVE"));
    }
    @AfterEach void close() { factory.close(); }

    @Test void movingDayPreservesEveryOtherPlanAndExerciseField() {
        var source = source();
        var draft = service.buildDraft(source, 3, 5);
        assertEquals(List.of(5, 6), draft.workoutPlan().days().stream().map(day -> day.dayOfWeek()).toList());
        assertEquals(List.of(3, 6), source.plan().days().stream().map(day -> day.dayOfWeek()).toList());
        assertEquals(source.plan().name(), draft.workoutPlan().name());
        assertEquals(source.plan().startsOn(), draft.workoutPlan().startsOn());
        assertEquals(source.plan().endsOn(), draft.workoutPlan().endsOn());
        assertEquals(source.plan().warnings(), draft.warnings());
        assertEquals(source.plan().assumptions(), draft.assumptions());
        for (int i = 0; i < 2; i++) {
            var before = source.plan().days().get(i);
            var after = draft.workoutPlan().days().get(i);
            assertEquals(before.title(), after.title());
            assertEquals(before.notes(), after.notes());
            assertEquals(before.estimatedMinutes(), after.estimatedMinutes());
            var oldExercise = before.exercises().getFirst();
            var newExercise = after.exercises().getFirst();
            assertEquals(oldExercise.exerciseId(), newExercise.exerciseId());
            assertEquals(oldExercise.sets(), newExercise.sets());
            assertEquals(oldExercise.targetRepsMin(), newExercise.targetRepsMin());
            assertEquals(oldExercise.targetRepsMax(), newExercise.targetRepsMax());
            assertEquals(oldExercise.targetWeightKg(), newExercise.targetWeightKg());
            assertEquals(oldExercise.restSeconds(), newExercise.restSeconds());
            assertEquals(oldExercise.tempo(), newExercise.tempo());
            assertEquals(oldExercise.notes(), newExercise.notes());
        }
        assertEquals(List.of(5, 6), service.requirements(7L, draft).trainingWeekdays());
        verify(workouts).getPlan(7L, 101L);
        verifyNoMoreInteractions(workouts);
    }

    @ParameterizedTest @ValueSource(strings={"BODYWEIGHT_ONLY", "PROFILE"})
    void preservesStructuredEquipmentScope(String scope) {
        var draft = service.buildDraft(source(), 3, 5);
        var base = service.requirements(7L, draft);
        var requirements = new WorkoutPlanRequirements(base.goal(), base.startsOn(), base.endsOn(),
                base.durationWeeks(), base.trainingDaysPerWeek(), base.maxSessionMinutes(),
                List.of(3, 6), WorkoutPlanRequirements.EquipmentScope.valueOf(scope));
        var step = new AgentStep();
        step.setOutputJson(json.writeValueAsString(WorkoutRequirementResolution.ready(requirements, List.of())));
        when(steps.selectWorkoutRequirementsForPlan(7L, 101L)).thenReturn(List.of(step));
        var revised = service.requirements(7L, draft);
        assertEquals(requirements.equipmentScope(), revised.equipmentScope());
        assertEquals(List.of(5, 6), revised.trainingWeekdays());
    }

    @Test void legacyOrManualPlanStillUsesProfile() {
        var draft = service.buildDraft(source(), 3, 5);
        assertEquals(WorkoutPlanRequirements.EquipmentScope.PROFILE, service.requirements(7L, draft).equipmentScope());
    }

    @ParameterizedTest @ValueSource(strings={"broken-json", "null", "{}"})
    void corruptSourceRequirementsAreRejected(String output) {
        var draft = service.buildDraft(source(), 3, 5);
        var step = new AgentStep(); step.setOutputJson(output);
        when(steps.selectWorkoutRequirementsForPlan(7L, 101L)).thenReturn(List.of(step));
        assertCode("WORKOUT_REVISION_UNAVAILABLE", () -> service.requirements(7L, draft));
    }

    @Test void duplicateSourceRequirementsAreRejected() {
        var draft = service.buildDraft(source(), 3, 5);
        when(steps.selectWorkoutRequirementsForPlan(7L, 101L)).thenReturn(List.of(new AgentStep(), new AgentStep()));
        assertCode("WORKOUT_REVISION_UNAVAILABLE", () -> service.requirements(7L, draft));
    }

    @ParameterizedTest @ValueSource(strings={"DRAFT", "ACTIVE", "PAUSED"})
    void supportedStatusesCanBeRevised(String status) {
        when(workouts.getPlan(7L, 101L)).thenReturn(plan(status));
        assertNotNull(source());
    }
    @ParameterizedTest @ValueSource(strings={"COMPLETED", "ARCHIVED"})
    void unsupportedStatusesAreRejected(String status) {
        when(workouts.getPlan(7L, 101L)).thenReturn(plan(status));
        assertCode("WORKOUT_REVISION_UNAVAILABLE", this::source);
    }
    @Test void staleVersionIsRejected() {
        assertCode("WORKOUT_REVISION_SOURCE_CHANGED", () -> service.loadSource(7L, new WorkoutRevisionRef(101L, 2)));
    }
    @Test void ownershipFailureIsPreserved() {
        when(workouts.getPlan(8L, 101L)).thenThrow(new BusinessException("PLAN_NOT_FOUND", "不存在", org.springframework.http.HttpStatus.NOT_FOUND));
        assertCode("PLAN_NOT_FOUND", () -> service.loadSource(8L, new WorkoutRevisionRef(101L, 3)));
    }
    @Test void occupiedTargetIsRejected() { assertCode("WORKOUT_REVISION_DAY_CONFLICT", () -> service.buildDraft(source(), 3, 6)); }
    @Test void missingSourceDayIsRejected() { assertCode("WORKOUT_REVISION_DAY_NOT_FOUND", () -> service.buildDraft(source(), 1, 5)); }
    @Test void unchangedDayIsRejected() { assertCode("WORKOUT_REVISION_NO_CHANGE", () -> service.buildDraft(source(), 3, 3)); }
    @ParameterizedTest @ValueSource(ints={0,8})
    void invalidWeekdayIsRejected(int weekday) { assertCode("VALIDATION_ERROR", () -> service.buildDraft(source(), 3, weekday)); }

    @Test void confirmationRejectsChangedSourceVersion() {
        var draft = service.buildDraft(source(), 3, 5);
        var current = new WorkoutPlan(); current.setVersion(4); current.setStatus("ACTIVE");
        when(plans.selectRevisionSourceForUpdate(7L, 101L)).thenReturn(current);
        assertCode("AGENT_CONFIRMATION_CONDITIONS_CHANGED", () -> service.verifySource(7L, draft));
    }
    @Test void confirmationRecomputesExpectedDraftAndRejectsTamperedChange() {
        var draft = service.buildDraft(source(), 3, 5);
        var current = new WorkoutPlan(); current.setVersion(3); current.setStatus("ACTIVE");
        when(plans.selectRevisionSourceForUpdate(7L, 101L)).thenReturn(current);
        service.verifySource(7L, draft);
        var tampered = new WorkoutPlanRevisionDraft(draft.workoutPlan(), List.of("额外内容"), draft.assumptions(), draft.revision());
        assertCode("AGENT_DRAFT_INVALID", () -> service.verifySource(7L, tampered));
    }
    @Test void twoTurnsMergeOnlyExplicitFields() {
        patch(new WorkoutRevisionResolver.Patch(WorkoutRevisionResolver.Action.MOVE_DAY, 3, null, List.of()));
        var first = resolver.resolve(source(), WorkoutTaskTestFixtures.context(null), "周三没空");
        assertFalse(first.ready()); assertNotNull(first.update()); assertTrue(first.reply().contains("移到"));
        var persisted = JsonMapper.builder().build().readValue(JsonMapper.builder().build().writeValueAsString(first.update().next()), WorkoutTaskState.class);
        patch(new WorkoutRevisionResolver.Patch(WorkoutRevisionResolver.Action.MOVE_DAY, null, 5, List.of()));
        var second = resolver.resolve(source(), WorkoutTaskTestFixtures.context(persisted), "周五");
        assertTrue(second.ready()); assertEquals(3, second.draft().revision().beforeDayOfWeek());
        assertEquals(5, second.draft().revision().afterDayOfWeek());
        assertEquals(first.update().next().taskId(), second.update().next().taskId());
    }
    @Test void explicitAmbiguityClearsOldValue() {
        var previous = pending();
        patch(new WorkoutRevisionResolver.Patch(WorkoutRevisionResolver.Action.MOVE_DAY, null, null, List.of(WorkoutRevisionResolver.Slot.FROM_DAY)));
        var turn = resolver.resolve(source(), WorkoutTaskTestFixtures.context(previous), "原来的星期也不确定了");
        assertNull(turn.update().next().revisionTask().fromDayOfWeek());
        assertTrue(turn.reply().contains("原计划"));
    }
    @Test void anotherPlanDoesNotReusePendingDay() {
        var previous = new WorkoutTaskState(1,"other",WorkoutTaskState.Phase.COLLECTING,WorkoutTaskState.emptyPatch(),Map.of(),List.of("to"),"哪天",null,new WorkoutRevisionTask(102,3,3,null));
        patch(new WorkoutRevisionResolver.Patch(WorkoutRevisionResolver.Action.MOVE_DAY, null, 5, List.of()));
        assertFalse(resolver.resolve(source(), WorkoutTaskTestFixtures.context(previous), "周五").ready());
    }
    @ParameterizedTest @ValueSource(strings={"UNSUPPORTED", "SAFETY_REVIEW"})
    void unsupportedOrPainFeedbackDoesNotGenerateDraft(String action) {
        patch(new WorkoutRevisionResolver.Patch(WorkoutRevisionResolver.Action.valueOf(action), null, null, List.of()));
        var turn = resolver.resolve(source(), WorkoutTaskTestFixtures.context(pending()), "替换动作/疼痛");
        assertFalse(turn.ready()); assertNull(turn.update()); assertNotNull(turn.reply());
    }
    @Test void invalidModelOutputIsRejected() {
        patch(new WorkoutRevisionResolver.Patch(WorkoutRevisionResolver.Action.MOVE_DAY, 3, 9, List.of()));
        assertCode("AGENT_OUTPUT_INVALID", () -> resolver.resolve(source(), WorkoutTaskTestFixtures.context(null), "移到周五"));
    }

    private WorkoutPlanRevisionService.Source source() { return service.loadSource(7L,new WorkoutRevisionRef(101L,3)); }
    private void patch(WorkoutRevisionResolver.Patch patch) { when(gateway.generateStructured(any(), eq(WorkoutRevisionResolver.Patch.class))).thenReturn(patch); }
    private static WorkoutTaskState pending() {
        return new WorkoutTaskState(1,"revision-task",WorkoutTaskState.Phase.COLLECTING,WorkoutTaskState.emptyPatch(),Map.of(),List.of("to"),"移到哪天",null,new WorkoutRevisionTask(101,3,3,null));
    }
    private static void assertCode(String code, org.junit.jupiter.api.function.Executable action) {
        assertEquals(code, assertThrows(BusinessException.class,action).getCode());
    }
    private static WorkoutPlanResponse plan(String status) {
        var exercise = new WorkoutPlanExerciseResponse(301L,10L,"测试动作",1,3,8,12,new BigDecimal("20.00"),90,"2-1-2","保持节奏");
        var days = List.of(new WorkoutPlanDayResponse(203L,1,3,"力量 A",30,"训练日说明",List.of(exercise)),
                new WorkoutPlanDayResponse(204L,2,6,"力量 B",35,null,List.of(exercise)));
        var date = LocalDate.of(2026,11,23);
        return new WorkoutPlanResponse(101L,"合成计划","MANUAL",status,"MUSCLE_GAIN",date,date.plusDays(27),4,2,3,List.of("原警告"),List.of("原假设"),days,null,null);
    }
}
