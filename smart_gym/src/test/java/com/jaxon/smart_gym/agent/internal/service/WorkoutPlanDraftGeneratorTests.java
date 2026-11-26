package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;
import com.jaxon.smart_gym.agent.internal.gateway.AgentModelGateway;
import com.jaxon.smart_gym.agent.internal.model.AgentPrompt;
import com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseCandidate;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanDraft;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements.EquipmentScope;
import com.jaxon.smart_gym.agent.internal.prompt.WorkoutPlanPromptBuilder;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest.WorkoutPlanDayRequest;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest.WorkoutPlanExerciseRequest;

import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import tools.jackson.databind.json.JsonMapper;


class WorkoutPlanDraftGeneratorTests {

    private static final LocalDate STARTS_ON =
            LocalDate.of(2026, 11, 11);

    private static final LocalDate ENDS_ON =
            LocalDate.of(2026, 12, 8);

    private static ValidatorFactory validatorFactory;

    private AgentModelGateway modelGateway;

    private WorkoutPlanDraftGenerator generator;

    @BeforeAll
    static void initializeValidator() {
        validatorFactory =
                Validation.buildDefaultValidatorFactory();
    }

    @AfterAll
    static void closeValidator() {
        validatorFactory.close();
    }

    @BeforeEach
    void setUp() {
        modelGateway = mock(AgentModelGateway.class);

        var promptBuilder = new WorkoutPlanPromptBuilder(
                JsonMapper.builder().build());

        var draftValidator = new WorkoutPlanDraftValidator(
                validatorFactory.getValidator());

        generator = new WorkoutPlanDraftGenerator(
                promptBuilder,
                modelGateway,
                draftValidator);
    }

    @Test
    void returnsValidatedDraftAndPassesPreparedDataToGateway() {
        WorkoutPlanDraft expected = draft(10L, 3, 30);

        when(modelGateway.generateStructured(
                any(AgentPrompt.class),
                eq(WorkoutPlanDraft.class)))
                .thenReturn(expected);

        WorkoutPlanDraft actual = generate();

        assertSame(expected, actual);

        var captor = ArgumentCaptor.forClass(
                AgentPrompt.class);

        verify(modelGateway).generateStructured(
                captor.capture(),
                eq(WorkoutPlanDraft.class));

        AgentPrompt prompt = captor.getValue();

        // 历史采用 JSON 输入，不重复加入模型消息列表。
        assertTrue(prompt.history().isEmpty());

        assertTrue(
                prompt.userMessage().contains("MUSCLE_GAIN"));

        assertTrue(
                prompt.userMessage().contains("2026-11-11"));

        assertTrue(
                prompt.userMessage().contains("俯卧撑"));
    }

    @ParameterizedTest(name = "{index}: {0}")
    @MethodSource("invalidDrafts")
    void rejectsInvalidModelOutput(
            String expectedMessage,
            WorkoutPlanDraft invalidDraft) {

        when(modelGateway.generateStructured(
                any(AgentPrompt.class),
                eq(WorkoutPlanDraft.class)))
                .thenReturn(invalidDraft);

        BusinessException failure = assertThrows(
                BusinessException.class,
                this::generate);

        assertEquals(
                "AGENT_OUTPUT_INVALID",
                failure.getCode());

        assertEquals(
                HttpStatus.BAD_GATEWAY,
                failure.getStatus());

        assertTrue(
                failure.getMessage().contains(expectedMessage),
                failure::getMessage);
    }

    static Stream<Arguments> invalidDrafts() {
        return Stream.of(
                Arguments.of(
                        "候选集合之外",
                        draft(999L, 3, 30)),

                Arguments.of(
                        "sets",
                        draft(10L, null, 30)),

                Arguments.of(
                        "超过本次时长上限",
                        draft(10L, 3, 46)));
    }

    @Test
    void rejectsEmptyCandidatesBeforeCallingModel() {
        assertThrows(
                IllegalArgumentException.class,
                () -> generator.generate(
                        "帮我制定四周训练计划",
                        List.of(),
                        context(),
                        requirements(),
                        List.of()));

        verifyNoInteractions(modelGateway);
    }

    @Test
    void rejectsInvalidRequirementsBeforeCallingModel() {
        var invalidRequirements = new WorkoutPlanRequirements(
                "MUSCLE_GAIN",
                STARTS_ON,
                ENDS_ON,
                4,
                0,
                45,
                List.of(),
                EquipmentScope.BODYWEIGHT_ONLY);

        assertThrows(
                IllegalArgumentException.class,
                () -> generator.generate(
                        "帮我制定四周训练计划",
                        List.of(),
                        context(),
                        invalidRequirements,
                        candidates()));

        verifyNoInteractions(modelGateway);
    }

    @Test
    void preservesModelFailure() {
        var expected = new BusinessException(
                "MODEL_UNAVAILABLE",
                "模型暂时不可用",
                HttpStatus.BAD_GATEWAY);

        when(modelGateway.generateStructured(
                any(AgentPrompt.class),
                eq(WorkoutPlanDraft.class)))
                .thenThrow(expected);

        BusinessException actual = assertThrows(
                BusinessException.class,
                this::generate);

        assertSame(expected, actual);
    }

    private WorkoutPlanDraft generate() {
        return generator.generate(
                "帮我制定四周训练计划",
                List.of(),
                context(),
                requirements(),
                candidates());
    }

    private static HealthCoachContext context() {
        return new HealthCoachContext(
                7L,
                STARTS_ON,
                "Asia/Shanghai",
                null,
                null,
                null,
                null,
                "BEGINNER",
                3,
                45,
                List.of("MUSCLE_GAIN"),
                List.of(),
                true,
                List.of(),
                List.of());
    }

    private static WorkoutPlanRequirements requirements() {
        return new WorkoutPlanRequirements(
                "MUSCLE_GAIN",
                STARTS_ON,
                ENDS_ON,
                4,
                3,
                45,
                List.of(1, 3, 5),
                EquipmentScope.BODYWEIGHT_ONLY);
    }

    private static List<WorkoutExerciseCandidate> candidates() {
        return List.of(
                new WorkoutExerciseCandidate(
                        10L,
                        "俯卧撑",
                        "BEGINNER",
                        List.of("胸部"),
                        90,
                        List.of(),
                        List.of()));
    }

    private static WorkoutPlanDraft draft(
            Long exerciseId,
            Integer sets,
            Integer estimatedMinutes) {

        var exercise = new WorkoutPlanExerciseRequest(
                exerciseId,
                sets,
                8,
                12,
                null,
                90,
                null,
                null);

        List<WorkoutPlanDayRequest> days = List.of(1, 3, 5)
                .stream()
                .map(weekday -> new WorkoutPlanDayRequest(
                        weekday,
                        "测试训练日",
                        estimatedMinutes,
                        null,
                        List.of(exercise)))
                .toList();

        var plan = new WorkoutPlanCreateRequest(
                "生成器测试草稿",
                "MUSCLE_GAIN",
                STARTS_ON,
                ENDS_ON,
                4,
                3,
                days);

        return new WorkoutPlanDraft(
                plan,
                List.of(),
                List.of());
    }
}