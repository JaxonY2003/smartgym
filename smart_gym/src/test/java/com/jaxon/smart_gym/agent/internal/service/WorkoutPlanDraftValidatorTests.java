package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;

import com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseCandidate;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanDraft;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements.EquipmentScope;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest.WorkoutPlanDayRequest;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest.WorkoutPlanExerciseRequest;

import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;

class WorkoutPlanDraftValidatorTests {

    private static final LocalDate STARTS_ON = LocalDate.of(2026, 11, 11);
    private static final LocalDate ENDS_ON = LocalDate.of(2026, 12, 8);
    private static final WorkoutPlanRequirements REQUIREMENTS = new WorkoutPlanRequirements("MUSCLE_GAIN",
            STARTS_ON, ENDS_ON, 4, 3, 45, List.of(1, 3, 5), EquipmentScope.BODYWEIGHT_ONLY);
    private static final List<WorkoutExerciseCandidate> CANDIDATES = List.of(new WorkoutExerciseCandidate(
            10L, "俯卧撑", "BEGINNER", List.of("胸部"), 90, List.of(), List.of()));

    private static ValidatorFactory factory;
    private static WorkoutPlanDraftValidator validator;

    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = new WorkoutPlanDraftValidator(factory.getValidator());
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    @ParameterizedTest(name = "{index}: {0}")
    @MethodSource("invalidExercises")
    void bothValidationEntriesRejectMissingOrInvalidExerciseFields(String field, WorkoutPlanExerciseRequest exercise) {
        assertBothReject(draft("MUSCLE_GAIN", 30, exercise), field);
    }

    static Stream<Arguments> invalidExercises() {
        return Stream.of(
                Arguments.of("sets", exercise(null, 8, 12, 90)),
                Arguments.of("targetRepsMin", exercise(3, null, 12, 90)),
                Arguments.of("targetRepsMax", exercise(3, 8, null, 90)),
                Arguments.of("restSeconds", exercise(3, 8, 12, null)),
                Arguments.of("sets", exercise(0, 8, 12, 90)),
                Arguments.of("targetRepsMin", exercise(3, 0, 12, 90)),
                Arguments.of("targetRepsMax", exercise(3, 8, 0, 90)),
                Arguments.of("restSeconds", exercise(3, 8, 12, -1)));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"UNKNOWN", ""})
    void bothValidationEntriesRejectMissingOrUnsupportedGoal(String goal) {
        // null 必须转换为模型输出错误，不能泄漏为 Set.contains(null) 的空指针异常。
        assertBothReject(draft(goal, 30, exercise(3, 8, 12, 90)), "训练目标");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {0, -1})
    void bothValidationEntriesRequirePositiveEstimatedMinutes(Integer estimatedMinutes) {
        assertBothReject(draft("MUSCLE_GAIN", estimatedMinutes, exercise(3, 8, 12, 90)), "estimatedMinutes");
    }

    @Test
    void bothValidationEntriesRejectInvertedRepRange() {
        assertBothReject(draft("MUSCLE_GAIN", 30, exercise(3, 12, 8, 90)), "下限不能大于上限");
    }

    @Test
    void bothValidationEntriesAcceptValidDraftWithNullWeightAndZeroRest() {
        var draft = draft("MUSCLE_GAIN", 30, exercise(3, 8, 12, 0));

        assertDoesNotThrow(() -> validator.validateStructure(draft));
        assertDoesNotThrow(() -> validator.validate(draft, REQUIREMENTS, CANDIDATES));
    }

    @Test
    void onlyFullValidationAppliesTheRequestSpecificTimeLimit() {
        var draft = draft("MUSCLE_GAIN", 46, exercise(3, 8, 12, 90));

        assertDoesNotThrow(() -> validator.validateStructure(draft));
        assertInvalid(() -> validator.validate(draft, REQUIREMENTS, CANDIDATES), "超过本次时长上限");
    }

    private static void assertBothReject(WorkoutPlanDraft draft, String messagePart) {
        assertInvalid(() -> validator.validateStructure(draft), messagePart);
        assertInvalid(() -> validator.validate(draft, REQUIREMENTS, CANDIDATES), messagePart);
    }

    private static void assertInvalid(Executable action, String messagePart) {
        var failure = assertThrows(BusinessException.class, action);
        assertAll(
                () -> assertEquals("AGENT_OUTPUT_INVALID", failure.getCode()),
                () -> assertEquals(HttpStatus.BAD_GATEWAY, failure.getStatus()),
                () -> assertTrue(failure.getMessage().contains(messagePart), failure::getMessage));
    }

    private static WorkoutPlanExerciseRequest exercise(Integer sets, Integer min, Integer max, Integer rest) {
        return new WorkoutPlanExerciseRequest(10L, sets, min, max, null, rest, null, null);
    }

    private static WorkoutPlanDraft draft(String goal, Integer estimatedMinutes, WorkoutPlanExerciseRequest exercise) {
        var days = List.of(1, 3, 5).stream().map(weekday -> new WorkoutPlanDayRequest(
                weekday, "训练日", estimatedMinutes, null, List.of(exercise))).toList();
        return new WorkoutPlanDraft(new WorkoutPlanCreateRequest("草稿校验测试", goal,
                STARTS_ON, ENDS_ON, 4, 3, days), List.of(), List.of());
    }
}
