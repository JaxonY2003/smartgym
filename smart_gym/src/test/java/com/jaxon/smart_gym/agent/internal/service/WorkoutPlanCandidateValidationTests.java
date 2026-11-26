package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseCandidate;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanDraft;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements.EquipmentScope;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest.WorkoutPlanDayRequest;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest.WorkoutPlanExerciseRequest;

import jakarta.validation.Validation;

class WorkoutPlanCandidateValidationTests {

    @Test
    void expandedCandidateSnapshotStillSupportsDraftValidationAndRejectsInventedIds() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = new WorkoutPlanDraftValidator(factory.getValidator());
            var requirements = WorkoutExerciseCandidateLoaderTests.requirements(EquipmentScope.BODYWEIGHT_ONLY);
            var candidates = List.of(new WorkoutExerciseCandidate(10L, "俯卧撑", "BEGINNER",
                    List.of("胸部"), 90, List.of(), List.of()));
            assertDoesNotThrow(() -> validator.validate(draft(10L), requirements, candidates));
            BusinessException failure = assertThrows(BusinessException.class,
                    () -> validator.validate(draft(999L), requirements, candidates));
            assertEquals("AGENT_OUTPUT_INVALID", failure.getCode());
        }
    }

    private WorkoutPlanDraft draft(long exerciseId) {
        var exercise = new WorkoutPlanExerciseRequest(exerciseId, 3, 8, 12, null, 90, null, null);
        var days = List.of(1, 3, 5).stream().map(weekday -> new WorkoutPlanDayRequest(
                weekday, "训练日", 30, null, List.of(exercise))).toList();
        return new WorkoutPlanDraft(new WorkoutPlanCreateRequest("候选校验测试", "MUSCLE_GAIN",
                LocalDate.of(2026, 11, 11), LocalDate.of(2026, 12, 8), 4, 3, days), List.of(), List.of());
    }
}
