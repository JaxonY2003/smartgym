package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;

import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;
import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext.EquipmentSnapshot;
import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext.HealthConstraintSnapshot;
import com.jaxon.smart_gym.agent.internal.model.WorkoutCandidateSelection;
import com.jaxon.smart_gym.agent.internal.model.WorkoutCandidateSelection.Status;
import com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseCandidate;
import com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseCandidate.EquipmentRequirement;
import com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseRecheckResult;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements.EquipmentScope;
import com.jaxon.smart_gym.profile.internal.service.AvoidedExerciseService;
import com.jaxon.smart_gym.training.internal.entity.Equipment;
import com.jaxon.smart_gym.training.internal.entity.Exercise;
import com.jaxon.smart_gym.training.internal.entity.ExerciseEquipment;
import com.jaxon.smart_gym.training.internal.entity.ExerciseMuscle;
import com.jaxon.smart_gym.training.internal.entity.MuscleGroup;
import com.jaxon.smart_gym.training.internal.mapper.EquipmentMapper;
import com.jaxon.smart_gym.training.internal.mapper.ExerciseEquipmentMapper;
import com.jaxon.smart_gym.training.internal.mapper.ExerciseMapper;
import com.jaxon.smart_gym.training.internal.mapper.ExerciseMuscleMapper;
import com.jaxon.smart_gym.training.internal.mapper.MuscleGroupMapper;

import tools.jackson.databind.json.JsonMapper;

class WorkoutExerciseCandidateLoaderTests {

    private final List<Exercise> exercises = new ArrayList<>();
    private final List<ExerciseEquipment> equipmentLinks = new ArrayList<>();
    private final List<ExerciseMuscle> muscleLinks = new ArrayList<>();
    private final List<Equipment> equipment = new ArrayList<>();
    private final List<MuscleGroup> muscles = new ArrayList<>();
    private ExerciseMapper exerciseMapper;
    private ExerciseEquipmentMapper equipmentLinkMapper;
    private WorkoutExerciseCandidateLoader loader;
    private AvoidedExerciseService avoidedExercises;
    private boolean configured;
    private String experience;
    private List<EquipmentSnapshot> stock;
    private List<HealthConstraintSnapshot> constraints;
    private List<Long> recent;

    @BeforeEach
    void setUp() {
        configured = true;
        experience = "BEGINNER";
        stock = List.of();
        constraints = List.of();
        recent = List.of();
        exerciseMapper = mock(ExerciseMapper.class);
        equipmentLinkMapper = mock(ExerciseEquipmentMapper.class);
        EquipmentMapper equipmentMapper = mock(EquipmentMapper.class);
        ExerciseMuscleMapper muscleLinkMapper = mock(ExerciseMuscleMapper.class);
        MuscleGroupMapper muscleMapper = mock(MuscleGroupMapper.class);
        when(exerciseMapper.selectList(any())).thenAnswer(call -> exercises);
        when(exerciseMapper.selectByIds(anyCollection())).thenAnswer(call -> {
            Collection<?> ids = call.getArgument(0);
            return exercises.stream().filter(item -> ids.contains(item.getId())).toList();
        });
        when(equipmentLinkMapper.selectList(any())).thenAnswer(call -> equipmentLinks);
        when(muscleLinkMapper.selectList(any())).thenAnswer(call -> muscleLinks);
        when(equipmentMapper.selectByIds(anyCollection())).thenAnswer(call -> {
            Collection<?> ids = call.getArgument(0);
            return equipment.stream().filter(item -> ids.contains(item.getId())).toList();
        });
        when(muscleMapper.selectByIds(anyCollection())).thenAnswer(call -> {
            Collection<?> ids = call.getArgument(0);
            return muscles.stream().filter(item -> ids.contains(item.getId())).toList();
        });
        avoidedExercises = mock(AvoidedExerciseService.class);
        loader = new WorkoutExerciseCandidateLoader(exerciseMapper, equipmentLinkMapper, equipmentMapper,
                muscleLinkMapper, muscleMapper,
                new WorkoutExerciseEligibilityEvaluator(JsonMapper.builder().build()),
                avoidedExercises);
        addEquipment(1L, "徒手", "BODYWEIGHT");
        addEquipment(2L, "哑铃", "FREE_WEIGHT");
        addEquipment(3L, "训练凳", "ACCESSORY");
        addEquipment(4L, "杠铃", "FREE_WEIGHT");
        addMuscle(1L, "胸部");
        addMuscle(2L, "腿部");
        addExercise(10L, "BEGINNER", 1L, 1L, null);
    }

    @Test
    void returnsNoCandidatesWhenPreferenceExcludesTheOnlyEligibleExercise() {
        when(avoidedExercises.listAvoidedExerciseIds(context().userId())).thenReturn(Set.of(10L));
        var selection = load(EquipmentScope.BODYWEIGHT_ONLY);
        assertEquals(Status.NO_CANDIDATES, selection.status());
        assertTrue(selection.candidates().isEmpty());
        assertEquals(List.of(10L), selection.excluded().stream().map(item -> item.exerciseId()).toList());
        assertEquals("USER_AVOIDED_EXERCISE", selection.excluded().getFirst().reasonCode());
    }

    @Test
    void preferenceLeavesOtherEligibleExercisesAvailable() {
        addExercise(11L, "BEGINNER", 2L, 1L, null);
        when(avoidedExercises.listAvoidedExerciseIds(context().userId())).thenReturn(Set.of(10L));

        var selection = load(EquipmentScope.BODYWEIGHT_ONLY);

        assertEquals(Status.READY, selection.status());
        assertEquals(List.of(11L), candidateIds(selection));
    }

    @Test
    void unknownEquipmentRequiresClarificationBeforeQueryingCatalog() {
        configured = false;
        var result = load(EquipmentScope.PROFILE);
        assertEquals(Status.NEEDS_CLARIFICATION, result.status());
        verifyNoInteractions(exerciseMapper);
    }

    @Test
    void explicitBodyweightOverridesUnknownProfileForThisRequestOnly() {
        configured = false;
        stock = List.of(new EquipmentSnapshot(2L, "哑铃", 2));
        var context = context();
        var result = loader.load(context, requirements(EquipmentScope.BODYWEIGHT_ONLY));
        assertEquals(Status.READY, result.status());
        assertEquals(List.of(10L), candidateIds(result));
        assertTrue(result.candidates().getFirst().requiredEquipment().isEmpty());
        assertFalse(context.equipmentConfigured());
        assertEquals(2, context.availableEquipment().getFirst().quantity());
    }

    @Test
    void explicitlyEmptyEquipmentOnlyAllowsBodyweight() {
        addExercise(11L, "BEGINNER", 1L, 2L, 2);
        var result = load(EquipmentScope.PROFILE);
        assertEquals(List.of(10L), candidateIds(result));
        assertEquals(11L, result.excluded().getFirst().exerciseId());
        assertEquals("EQUIPMENT_NOT_USABLE", result.excluded().getFirst().reasonCode());
    }

    @Test
    void oneDumbbellCannotSatisfyARequiredPairButTwoCan() {
        addExercise(11L, "BEGINNER", 1L, 2L, 2);
        stock = List.of(new EquipmentSnapshot(2L, "哑铃", 1));
        var insufficient = load(EquipmentScope.PROFILE);
        assertEquals(List.of(10L), candidateIds(insufficient));
        assertTrue(insufficient.excluded().getFirst().reason().contains("需要 2，可用 1"));
        stock = List.of(new EquipmentSnapshot(2L, "哑铃", 2));
        var sufficient = load(EquipmentScope.PROFILE);
        assertEquals(List.of(10L, 11L), candidateIds(sufficient));
        assertEquals(List.of(new EquipmentRequirement(2L, 2)), sufficient.candidates().get(1).requiredEquipment());
    }

    @Test
    void everyRequiredPhysicalEquipmentMustBePresent() {
        addExercise(11L, "BEGINNER", 1L, 4L, 1);
        addLink(11L, 3L, true, 1);
        stock = List.of(new EquipmentSnapshot(4L, "杠铃", 1));
        assertEquals(List.of(10L), candidateIds(load(EquipmentScope.PROFILE)));
        stock = List.of(new EquipmentSnapshot(4L, "杠铃", 1), new EquipmentSnapshot(3L, "训练凳", 1));
        assertEquals(List.of(10L, 11L), candidateIds(load(EquipmentScope.PROFILE)));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {0, -1})
    void unknownOrInvalidRequiredQuantityNeverDefaultsToOne(Integer quantity) {
        addExercise(11L, "BEGINNER", 1L, 2L, quantity);
        stock = List.of(new EquipmentSnapshot(2L, "哑铃", 10));
        var result = load(EquipmentScope.PROFILE);
        assertEquals(List.of(10L), candidateIds(result));
        assertTrue(result.excluded().getFirst().reason().contains("数量尚未维护或不合法"));
    }

    @Test
    void optionalEquipmentDoesNotBecomeMandatoryEvenWhenMissingOrInactive() {
        addLink(10L, 999L, false, null);
        equipment.get(2).setStatus("INACTIVE");
        addLink(10L, 3L, false, null);
        assertEquals(Status.READY, load(EquipmentScope.PROFILE).status());
    }

    @Test
    void bodyweightScopeExcludesPhysicalRequirementsEvenIfProfileHasStock() {
        addExercise(11L, "BEGINNER", 1L, 2L, 2);
        stock = List.of(new EquipmentSnapshot(2L, "哑铃", 2));
        assertEquals(List.of(10L), candidateIds(load(EquipmentScope.BODYWEIGHT_ONLY)));
    }

    @Test
    void missingRequiredLinksCannotMasqueradeAsBodyweight() {
        equipmentLinks.clear();
        addLink(10L, 2L, false, 1);
        var result = load(EquipmentScope.PROFILE);
        assertEquals(Status.NO_CANDIDATES, result.status());
        assertTrue(result.excluded().getFirst().reason().contains("缺少必需器械声明"));
    }

    @Test
    void inactiveOrMissingRequiredEquipmentIsRejectedDespiteSnapshotStock() {
        addExercise(11L, "BEGINNER", 1L, 2L, 2);
        stock = List.of(new EquipmentSnapshot(2L, "哑铃", 2));
        equipment.get(1).setStatus("INACTIVE");
        assertEquals(List.of(10L), candidateIds(load(EquipmentScope.PROFILE)));
        equipment.remove(1);
        assertEquals(List.of(10L), candidateIds(load(EquipmentScope.PROFILE)));
    }

    @Test
    void unknownRequiredFlagIsRejected() {
        equipmentLinks.getFirst().setRequired(null);
        assertEquals(Status.NO_CANDIDATES, load(EquipmentScope.PROFILE).status());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"UNKNOWN", "beginner"})
    void unknownExperienceRequiresClarificationWithoutNullPointerException(String value) {
        experience = value;
        assertEquals(Status.NEEDS_CLARIFICATION, load(EquipmentScope.PROFILE).status());
        verifyNoInteractions(exerciseMapper);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"UNKNOWN", "INTERMEDIATE", "ADVANCED"})
    void unknownOrExcessiveDifficultyIsExcluded(String value) {
        exercises.getFirst().setDifficulty(value);
        var result = load(EquipmentScope.PROFILE);
        assertEquals(Status.NO_CANDIDATES, result.status());
        assertEquals("DIFFICULTY_NOT_ALLOWED", result.excluded().getFirst().reasonCode());
    }

    @Test
    void advancedUserCanUseAllMaintainedDifficultyLevels() {
        experience = "ADVANCED";
        addExercise(11L, "INTERMEDIATE", 1L, 1L, null);
        addExercise(12L, "ADVANCED", 1L, 1L, null);
        assertEquals(List.of(10L, 11L, 12L), candidateIds(load(EquipmentScope.PROFILE)));
    }

    @Test
    void unknownOrPresentHealthConstraintsRequireReview() {
        constraints = null;
        assertEquals(Status.REQUIRES_REVIEW, load(EquipmentScope.PROFILE).status());
        constraints = List.of(new HealthConstraintSnapshot("INJURY", "KNEE", "MILD", "膝部不适"));
        assertEquals(Status.REQUIRES_REVIEW, load(EquipmentScope.PROFILE).status());
        verifyNoInteractions(exerciseMapper);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "null", "{}", "[", "[1]", "[null]", "[] []", "[\"\"]", "[\" \" ]", "\"肩部不适\""})
    void invalidContraindicationMetadataIsExcludedInsteadOfErased(String json) {
        exercises.getFirst().setContraindicationsJson(json);
        var result = load(EquipmentScope.PROFILE);
        assertEquals(Status.NO_CANDIDATES, result.status());
        assertEquals("CONTRAINDICATION_DATA_INVALID", result.excluded().getFirst().reasonCode());
    }

    @Test
    void validContraindicationsArePreservedInImmutableSnapshot() {
        exercises.getFirst().setContraindicationsJson("[\"已维护的禁忌说明\"]");
        var result = load(EquipmentScope.PROFILE);
        var candidate = result.candidates().getFirst();
        exercises.getFirst().setName("目录后来更名");
        assertEquals("动作10", candidate.name());
        assertEquals(List.of("已维护的禁忌说明"), candidate.contraindications());
        assertThrows(UnsupportedOperationException.class, () -> candidate.primaryMuscles().add("其他"));
        assertThrows(UnsupportedOperationException.class, () -> result.candidates().clear());
    }

    @Test
    void missingOrInactivePrimaryMuscleIsRejected() {
        muscleLinks.clear();
        assertEquals(Status.NO_CANDIDATES, load(EquipmentScope.PROFILE).status());
        addMuscleLink(10L, 1L);
        muscles.getFirst().setStatus("INACTIVE");
        var result = load(EquipmentScope.PROFILE);
        assertEquals("PRIMARY_MUSCLE_MISSING", result.excluded().getFirst().reasonCode());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {-1})
    void invalidRestMetadataIsExcluded(Integer value) {
        exercises.getFirst().setDefaultRestSeconds(value);
        assertEquals("REST_RULE_INVALID", load(EquipmentScope.PROFILE).excluded().getFirst().reasonCode());
    }

    @Test
    void recentActionsAreRetainedButRankAfterNonRecentActions() {
        addExercise(11L, "BEGINNER", 2L, 1L, null);
        recent = List.of(10L);
        assertEquals(List.of(11L, 10L), candidateIds(load(EquipmentScope.PROFILE)));
    }

    @Test
    void filteringPrecedesLimitAndRoundRobinKeepsMuscleCoverage() {
        for (long id = 11; id <= 60; id++) {
            addExercise(id, "BEGINNER", 1L, 1L, null);
        }
        addExercise(100L, "BEGINNER", 2L, 1L, null);
        var result = load(EquipmentScope.PROFILE);
        assertEquals(WorkoutExerciseCandidateLoader.MAX_CANDIDATES, result.candidates().size());
        assertEquals(List.of(10L, 100L), candidateIds(result).subList(0, 2));
        // 前 40 个均不可用时，不能因为预先截断而漏掉第 41 个有效动作。
        exercises.stream().filter(item -> item.getId() <= 49L).forEach(item -> item.setDifficulty("ADVANCED"));
        var filtered = load(EquipmentScope.PROFILE);
        assertEquals(Status.READY, filtered.status());
        assertTrue(candidateIds(filtered).contains(100L));
        assertEquals(12, filtered.candidates().size());
        assertEquals(40, filtered.excluded().size());
    }

    @Test
    void emptyReviewedCatalogIsABusinessResult() {
        exercises.clear();
        var result = load(EquipmentScope.PROFILE);
        assertEquals(Status.NO_CANDIDATES, result.status());
        assertTrue(result.excluded().isEmpty());
        verifyNoInteractions(equipmentLinkMapper);
    }

    @Test
    void databaseFailuresPropagateRatherThanBecomeNoCandidates() {
        var failure = new DataAccessResourceFailureException("test database unavailable");
        when(exerciseMapper.selectList(any())).thenThrow(failure);
        assertSame(failure, assertThrows(DataAccessResourceFailureException.class, () -> load(EquipmentScope.PROFILE)));
    }

    @Test
    void duplicateStockIsAProgrammingErrorAndCannotBeAddedTogether() {
        stock = List.of(new EquipmentSnapshot(2L, "哑铃", 1), new EquipmentSnapshot(2L, "哑铃", 1));
        assertThrows(IllegalArgumentException.class, () -> load(EquipmentScope.PROFILE));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {0, -1})
    void invalidSnapshotQuantityIsAProgrammingError(Integer value) {
        stock = List.of(new EquipmentSnapshot(2L, "哑铃", value));
        assertThrows(IllegalArgumentException.class, () -> load(EquipmentScope.PROFILE));
    }

    @Test
    void explicitIdRecheckDoesNotApplyGenerationLimitOrRecentRanking() {
        for (long id = 11; id <= 60; id++) {
            addExercise(id, "BEGINNER", 1L, 1L, null);
        }
        recent = List.of(60L);

        var generated = load(EquipmentScope.PROFILE);
        assertEquals(40, generated.candidates().size());
        assertFalse(candidateIds(generated).contains(60L));

        var result = recheck(exercises.stream().map(Exercise::getId).toList());
        assertTrue(result.allEligible());
        assertEquals(51, result.candidates().size());
        assertTrue(result.excluded().isEmpty());
        assertTrue(result.candidates().stream().anyMatch(item -> item.exerciseId().equals(60L)));
    }

    @Test
    void explicitIdRecheckDistinguishesInactiveUnapprovedAndMissingActions() {
        addExercise(11L, "BEGINNER", 1L, 1L, null);
        addExercise(12L, "BEGINNER", 1L, 1L, null);
        exercises.get(1).setStatus("INACTIVE");
        exercises.get(2).setAgentPlanEligible(false);

        var result = recheck(List.of(10L, 11L, 12L, 999L));
        assertFalse(result.allEligible());
        assertEquals(WorkoutExerciseRecheckResult.Status.EXERCISES_REJECTED, result.status());
        assertEquals(List.of(10L), recheckedIds(result));
        assertEquals(List.of(11L, 12L, 999L),
                result.excluded().stream().map(item -> item.exerciseId()).toList());
        assertEquals(List.of("EXERCISE_INACTIVE", "AGENT_PLAN_NOT_ELIGIBLE", "EXERCISE_NOT_FOUND"),
                result.excluded().stream().map(item -> item.reasonCode()).toList());
    }

    @Test
    void explicitIdRecheckRejectsAnAvoidedExerciseAndKeepsOtherEligibleActions() {
        addExercise(11L, "BEGINNER", 2L, 1L, null);
        when(avoidedExercises.listAvoidedExerciseIds(context().userId())).thenReturn(Set.of(10L));

        var result = recheck(List.of(10L, 11L));

        assertEquals(WorkoutExerciseRecheckResult.Status.EXERCISES_REJECTED, result.status());
        assertEquals(List.of(11L), recheckedIds(result));
        assertEquals(List.of(10L), result.excluded().stream().map(item -> item.exerciseId()).toList());
        assertEquals("USER_AVOIDED_EXERCISE", result.excluded().getFirst().reasonCode());
    }

    @Test
    void explicitIdRecheckDeduplicatesAndDoesNotIncludeUnrequestedActions() {
        addExercise(11L, "BEGINNER", 1L, 1L, null);

        var result = recheck(List.of(11L, 11L));
        assertTrue(result.allEligible());
        assertEquals(List.of(11L), result.requestedExerciseIds());
        assertEquals(List.of(11L), recheckedIds(result));
        assertTrue(result.excluded().isEmpty());
        verify(exerciseMapper).selectByIds(List.of(11L));
        verify(exerciseMapper, never()).selectList(any());
    }

    @Test
    void explicitIdRecheckDoesNotMistakeAnUnrequestedValidActionForSuccess() {
        var result = recheck(List.of(999L));
        assertFalse(result.allEligible());
        assertTrue(result.candidates().isEmpty());
        assertEquals(List.of(999L), result.excluded().stream().map(item -> item.exerciseId()).toList());
        assertEquals("EXERCISE_NOT_FOUND", result.excluded().getFirst().reasonCode());
    }

    @Test
    void explicitIdRecheckUsesExperienceAndEquipmentQuantityOnEachCall() {
        addExercise(11L, "INTERMEDIATE", 1L, 2L, 2);
        experience = "INTERMEDIATE";
        stock = List.of(new EquipmentSnapshot(2L, "哑铃", 2));
        assertTrue(recheck(List.of(11L)).allEligible());

        experience = "BEGINNER";
        assertEquals("DIFFICULTY_NOT_ALLOWED", recheck(List.of(11L)).excluded().getFirst().reasonCode());

        experience = "INTERMEDIATE";
        stock = List.of(new EquipmentSnapshot(2L, "哑铃", 1));
        assertEquals("EQUIPMENT_NOT_USABLE", recheck(List.of(11L)).excluded().getFirst().reasonCode());
    }

    @Test
    void explicitBodyweightRecheckDoesNotRequireEquipmentConfiguration() {
        configured = false;
        addExercise(11L, "BEGINNER", 1L, 2L, 2);
        stock = List.of(new EquipmentSnapshot(2L, "哑铃", 2));

        var result = loader.recheckByIds(context(), requirements(EquipmentScope.BODYWEIGHT_ONLY),
                List.of(10L, 11L));
        assertEquals(List.of(10L), recheckedIds(result));
        assertEquals("EQUIPMENT_NOT_USABLE", result.excluded().getFirst().reasonCode());
        assertFalse(result.allEligible());
    }

    @Test
    void contextNotReadyReportsEveryRequestedIdWithoutQueryingCatalog() {
        configured = false;
        var result = recheck(List.of(10L, 999L));
        assertEquals(WorkoutExerciseRecheckResult.Status.CONTEXT_NOT_READY, result.status());
        assertFalse(result.allEligible());
        assertTrue(result.candidates().isEmpty());
        assertEquals(List.of(10L, 999L), result.excluded().stream().map(item -> item.exerciseId()).toList());
        assertTrue(result.excluded().stream()
                .allMatch(item -> item.reasonCode().equals("CONTEXT_NEEDS_CLARIFICATION")));
        verifyNoInteractions(exerciseMapper);
    }

    @Test
    void unknownOrPresentHealthConstraintsAlsoBlockExplicitIdRecheck() {
        constraints = null;
        var unknown = recheck(List.of(10L));
        assertEquals(WorkoutExerciseRecheckResult.Status.CONTEXT_NOT_READY, unknown.status());
        assertEquals("CONTEXT_REQUIRES_REVIEW", unknown.excluded().getFirst().reasonCode());

        constraints = List.of(new HealthConstraintSnapshot("INJURY", "KNEE", "MILD", "虚构限制"));
        var constrained = recheck(List.of(10L));
        assertFalse(constrained.allEligible());
        assertEquals("CONTEXT_REQUIRES_REVIEW", constrained.excluded().getFirst().reasonCode());
        verifyNoInteractions(exerciseMapper);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(longs = {0, -1})
    void invalidExplicitIdIsRejectedBeforeQueryingCatalog(Long id) {
        assertThrows(IllegalArgumentException.class, () -> recheck(java.util.Arrays.asList(10L, id)));
        verifyNoInteractions(exerciseMapper);
    }

    @Test
    void nullOrEmptyExplicitIdCollectionIsRejectedBeforeQueryingCatalog() {
        assertThrows(NullPointerException.class, () -> recheck(null));
        assertThrows(IllegalArgumentException.class, () -> recheck(List.of()));
        verifyNoInteractions(exerciseMapper);
    }

    @Test
    void explicitIdRecheckDoesNotTurnDatabaseFailuresIntoBusinessRejections() {
        var failure = new DataAccessResourceFailureException("test database unavailable");
        when(exerciseMapper.selectByIds(anyCollection())).thenThrow(failure);
        assertSame(failure, assertThrows(DataAccessResourceFailureException.class,
                () -> recheck(List.of(10L))));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" "})
    void invalidExerciseNameRemainsAnExplicitCatalogRejection(String name) {
        exercises.getFirst().setName(name);
        var result = assertDoesNotThrow(() -> load(EquipmentScope.PROFILE));
        assertEquals(Status.NO_CANDIDATES, result.status());
        assertEquals("EXERCISE_DATA_INVALID", result.excluded().getFirst().reasonCode());

        var rechecked = assertDoesNotThrow(() -> recheck(List.of(10L)));
        assertFalse(rechecked.allEligible());
        assertTrue(rechecked.candidates().isEmpty());
        assertEquals("EXERCISE_DATA_INVALID", rechecked.excluded().getFirst().reasonCode());
    }

    private WorkoutExerciseRecheckResult recheck(Collection<Long> ids) {
        // Direct object invocation tests the business logic; the Spring transaction contract
        // is covered by WorkoutExerciseCandidateIntegrationTests.
        return loader.recheckByIds(context(), requirements(EquipmentScope.PROFILE), ids);
    }

    private List<Long> recheckedIds(WorkoutExerciseRecheckResult result) {
        return result.candidates().stream().map(WorkoutExerciseCandidate::exerciseId).toList();
    }

    private WorkoutCandidateSelection load(EquipmentScope scope) {
        return loader.load(context(), requirements(scope));
    }

    private HealthCoachContext context() {
        return new HealthCoachContext(1L, LocalDate.of(2026, 11, 11), "Asia/Shanghai", null, null, null, null,
                experience, 3, 45, List.of("MUSCLE_GAIN"), constraints, configured, stock, recent);
    }

    static WorkoutPlanRequirements requirements(EquipmentScope scope) {
        return new WorkoutPlanRequirements("MUSCLE_GAIN", LocalDate.of(2026, 11, 11), LocalDate.of(2026, 12, 8),
                4, 3, 45, List.of(), scope);
    }

    private List<Long> candidateIds(WorkoutCandidateSelection result) {
        return result.candidates().stream().map(WorkoutExerciseCandidate::exerciseId).toList();
    }

    private void addEquipment(long id, String name, String category) {
        var item = new Equipment();
        item.setId(id);
        item.setName(name);
        item.setCategory(category);
        item.setStatus("ACTIVE");
        equipment.add(item);
    }

    private void addMuscle(long id, String name) {
        var muscle = new MuscleGroup();
        muscle.setId(id);
        muscle.setName(name);
        muscle.setStatus("ACTIVE");
        muscle.setSortOrder((int) id);
        muscles.add(muscle);
    }

    private void addExercise(long id, String difficulty, long muscleId, long equipmentId, Integer quantity) {
        var item = new Exercise();
        item.setId(id);
        item.setName("动作" + id);
        item.setDifficulty(difficulty);
        item.setDefaultRestSeconds(90);
        item.setContraindicationsJson("[]");
        item.setStatus("ACTIVE");
        item.setAgentPlanEligible(true);
        exercises.add(item);
        addMuscleLink(id, muscleId);
        addLink(id, equipmentId, true, quantity);
    }

    private void addMuscleLink(long exerciseId, long muscleId) {
        var link = new ExerciseMuscle();
        link.setExerciseId(exerciseId);
        link.setMuscleGroupId(muscleId);
        link.setMuscleRole("PRIMARY");
        muscleLinks.add(link);
    }

    private void addLink(long exerciseId, long equipmentId, Boolean required, Integer quantity) {
        var link = new ExerciseEquipment();
        link.setExerciseId(exerciseId);
        link.setEquipmentId(equipmentId);
        link.setRequired(required);
        link.setRequiredQuantity(quantity);
        equipmentLinks.add(link);
    }
}
