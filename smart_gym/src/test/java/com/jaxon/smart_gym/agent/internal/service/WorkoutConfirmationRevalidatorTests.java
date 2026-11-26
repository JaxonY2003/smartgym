package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.LongStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;

import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;
import com.jaxon.smart_gym.agent.internal.context.WorkoutConfirmationContextLoader;
import com.jaxon.smart_gym.agent.internal.model.WorkoutCandidateSelection.ExcludedExercise;
import com.jaxon.smart_gym.agent.internal.model.WorkoutConfirmationContext;
import com.jaxon.smart_gym.agent.internal.model.WorkoutConfirmationContext.Problem;
import com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseCandidate;
import com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseRecheckResult;
import com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseRecheckResult.Status;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanDraft;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements.EquipmentScope;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest.WorkoutPlanDayRequest;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest.WorkoutPlanExerciseRequest;

/** Extraction and error-boundary tests; real transaction/locking behavior lives in the MySQL suite. */
class WorkoutConfirmationRevalidatorTests {
    private static final Long USER = 1001L;
    private static final LocalDate START = LocalDate.of(2026, 11, 16);
    private static final WorkoutPlanRequirements REQUIREMENTS = new WorkoutPlanRequirements(
            "MUSCLE_GAIN", START, START.plusDays(6), 1, 7, 90, List.of(), EquipmentScope.BODYWEIGHT_ONLY);

    private WorkoutCatalogLockService locks;
    private WorkoutConfirmationContextLoader contexts;
    private WorkoutExerciseCandidateLoader candidates;
    private WorkoutConfirmationRevalidator revalidator;
    private HealthCoachContext health;

    @BeforeEach
    void setUp() {
        locks = mock(WorkoutCatalogLockService.class);
        contexts = mock(WorkoutConfirmationContextLoader.class);
        candidates = mock(WorkoutExerciseCandidateLoader.class);
        revalidator = new WorkoutConfirmationRevalidator(locks, contexts, candidates);
        health = new HealthCoachContext(USER, START, "UTC", null, null, null, null,
                "BEGINNER", 7, 90, List.of("MUSCLE_GAIN"), List.of(), false, List.of(), List.of());
        when(contexts.load(USER, REQUIREMENTS)).thenReturn(new WorkoutConfirmationContext(health, null, List.of()));
    }

    @Test
    void deduplicatesAllDaysAndKeepsOriginalRequirementsWithoutRunningGeneration() {
        var ids = List.of(2L, 9L);
        when(candidates.recheckByIds(same(health), same(REQUIREMENTS), eq(ids)))
                .thenReturn(eligible(ids));
        revalidator.revalidate(USER, draft(List.of(9L, 2L, 9L, 2L)), REQUIREMENTS);

        var order = inOrder(locks, contexts, candidates);
        order.verify(locks).lockForConfirmation();
        order.verify(contexts).load(USER, REQUIREMENTS);
        order.verify(candidates).recheckByIds(same(health), same(REQUIREMENTS), eq(ids));
        verifyNoMoreInteractions(locks, contexts, candidates);
    }

    @Test
    void passesEveryExplicitIdBeyondGenerationCandidateLimit() {
        var ids = LongStream.rangeClosed(1, 42).boxed().toList();
        when(candidates.recheckByIds(same(health), same(REQUIREMENTS), eq(ids)))
                .thenReturn(eligible(ids));
        revalidator.revalidate(USER, draft(ids.reversed()), REQUIREMENTS);
        verify(candidates).recheckByIds(same(health), same(REQUIREMENTS), eq(ids));
        verifyNoMoreInteractions(candidates);
    }

    @Test
    void invalidCurrentHealthDataBlocksBeforeExerciseChecks() {
        when(contexts.load(USER, REQUIREMENTS)).thenReturn(new WorkoutConfirmationContext(
                health, null, List.of(new Problem("HEALTH_CONSTRAINT_PERIOD_INVALID", "限制日期非法"))));
        var error = assertChanged(() -> revalidator.revalidate(USER, draft(List.of(1L)), REQUIREMENTS));
        assertEquals("限制日期非法", error.getMessage());
        verifyNoInteractions(candidates);
    }

    @Test
    void medicalNoticeBlocksBeforeExerciseChecks() {
        when(contexts.load(USER, REQUIREMENTS)).thenReturn(new WorkoutConfirmationContext(
                health, "虚构验收医疗提示", List.of()));
        var error = assertChanged(() -> revalidator.revalidate(USER, draft(List.of(1L)), REQUIREMENTS));
        assertTrue(error.getMessage().contains("医疗提示"));
        verifyNoInteractions(candidates);
    }

    @Test
    void currentContextNotReadyReturnsConditionsChanged() {
        when(candidates.recheckByIds(same(health), same(REQUIREMENTS), eq(List.of(1L))))
                .thenReturn(new WorkoutExerciseRecheckResult(Status.CONTEXT_NOT_READY, List.of(1L), List.of(),
                        List.of(new ExcludedExercise(1L, "CONTEXT_REQUIRES_REVIEW", "需要人工核对")), "需要人工核对"));
        var error = assertChanged(() -> revalidator.revalidate(USER, draft(List.of(1L)), REQUIREMENTS));
        assertEquals("需要人工核对", error.getMessage());
    }

    @Test
    void oneRejectedExercisePreventsWholePlanAcceptance() {
        when(candidates.recheckByIds(same(health), same(REQUIREMENTS), eq(List.of(1L, 2L))))
                .thenReturn(new WorkoutExerciseRecheckResult(Status.EXERCISES_REJECTED, List.of(1L, 2L),
                        List.of(candidate(1L)), List.of(new ExcludedExercise(2L, "EXERCISE_INACTIVE", "动作已停用")),
                        "部分动作不合格"));
        var error = assertChanged(() -> revalidator.revalidate(USER, draft(List.of(2L, 1L)), REQUIREMENTS));
        assertTrue(error.getMessage().contains("动作 2：动作已停用"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"LOCK", "CONTEXT", "RECHECK"})
    void infrastructureFailureIsNotConvertedToBusinessConflict(String stage) {
        var failure = new DataAccessResourceFailureException("模拟数据库故障");
        switch (stage) {
            case "LOCK" -> doThrow(failure).when(locks).lockForConfirmation();
            case "CONTEXT" -> when(contexts.load(USER, REQUIREMENTS)).thenThrow(failure);
            case "RECHECK" -> when(candidates.recheckByIds(any(), any(), anyCollection())).thenThrow(failure);
            default -> throw new IllegalArgumentException(stage);
        }
        assertSame(failure, assertThrows(DataAccessResourceFailureException.class,
                () -> revalidator.revalidate(USER, draft(List.of(1L)), REQUIREMENTS)));
        if (stage.equals("LOCK")) verifyNoInteractions(contexts, candidates);
        if (stage.equals("CONTEXT")) verifyNoInteractions(candidates);
    }

    private static BusinessException assertChanged(org.junit.jupiter.api.function.Executable action) {
        var error = assertThrows(BusinessException.class, action);
        assertEquals("AGENT_CONFIRMATION_CONDITIONS_CHANGED", error.getCode());
        assertEquals(HttpStatus.CONFLICT, error.getStatus());
        return error;
    }

    private static WorkoutExerciseRecheckResult eligible(List<Long> ids) {
        return new WorkoutExerciseRecheckResult(Status.ALL_ELIGIBLE, ids,
                ids.stream().map(WorkoutConfirmationRevalidatorTests::candidate).toList(), List.of(), "全部合格");
    }

    private static WorkoutExerciseCandidate candidate(Long id) {
        return new WorkoutExerciseCandidate(id, "验收动作" + id, "BEGINNER", List.of("胸部"), 90, List.of(), List.of());
    }

    private static WorkoutPlanDraft draft(List<Long> ids) {
        // Repeated movements occur across days; each day itself has no duplicate ID.
        var days = new java.util.ArrayList<WorkoutPlanDayRequest>();
        for (int day = 0; day < 7; day++) {
            List<Long> dayIds = ids.size() <= 6
                    ? List.of(ids.get(day % ids.size()))
                    : ids.subList(day * 6, Math.min(day * 6 + 6, ids.size()));
            var exercises = dayIds.stream()
                    .map(id -> new WorkoutPlanExerciseRequest(id, 3, 8, 12, null, 90, null, null)).toList();
            days.add(new WorkoutPlanDayRequest(day + 1, "验收训练日", 60, null, exercises));
        }
        return new WorkoutPlanDraft(new WorkoutPlanCreateRequest("确认复核验收", "MUSCLE_GAIN", START,
                START.plusDays(6), 1, days.size(), days), List.of(), List.of());
    }
}
