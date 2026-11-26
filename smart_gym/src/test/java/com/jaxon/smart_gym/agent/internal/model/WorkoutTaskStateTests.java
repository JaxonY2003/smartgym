package com.jaxon.smart_gym.agent.internal.model;

import static org.junit.jupiter.api.Assertions.*;
import static com.jaxon.smart_gym.agent.internal.service.WorkoutTaskTestFixtures.*;

import java.util.*;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.ai.converter.BeanOutputConverter;

import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementPatch.Field;
import tools.jackson.databind.json.JsonMapper;

class WorkoutTaskStateTests {
    private final JsonMapper json = JsonMapper.builder().build();

    @Test void jacksonRoundTripPreservesEnumsDatesAndSources() {
        var original = state(fullPatch());
        assertEquals(original, json.readValue(json.writeValueAsString(original), WorkoutTaskState.class));
    }
    @Test void extractionUsesTheProductionStructuredOutputConverter() {
        var extraction = new WorkoutTaskState.Extraction(WorkoutTaskState.Action.CONTINUE, null, fullPatch());
        var converter = new BeanOutputConverter<>(WorkoutTaskState.Extraction.class);
        assertEquals(extraction, converter.convert(json.writeValueAsString(extraction)));
        assertTrue(converter.getJsonSchema().contains("RESTART"));
    }
    @Test void promptHintContainsOnlyBoundedTaskFacts() {
        var hint = state(fullPatch()).promptHint();
        assertEquals(Set.of("taskType", "phase", "explicit", "missingFields", "lastQuestion"), hint.keySet());
        String encoded = json.writeValueAsString(hint);
        assertFalse(encoded.contains("run_previous"));
        assertFalse(encoded.contains("userId"));
        assertFalse(encoded.contains("sources"));
    }
    @Test void mutableInputCollectionsCannotChangeSavedState() {
        var weekdays = new ArrayList<>(List.of(1, 3, 5));
        var unresolved = new ArrayList<Field>();
        var patch = new WorkoutRequirementPatch(null, null, null, null, null, weekdays, null, unresolved);
        var sources = new EnumMap<Field, WorkoutTaskState.FieldSource>(Field.class);
        sources.put(Field.TRAINING_WEEKDAYS, new WorkoutTaskState.FieldSource("run_old", 1, DATE));
        var missing = new ArrayList<>(List.of("goal"));
        var state = new WorkoutTaskState(1, "wt_test", WorkoutTaskState.Phase.COLLECTING, patch, sources, missing, "目标是什么？");
        weekdays.clear(); unresolved.add(Field.GOAL); sources.clear(); missing.clear();
        assertEquals(List.of(1, 3, 5), state.explicit().trainingWeekdays());
        assertTrue(state.explicit().unresolvedFields().isEmpty());
        assertEquals(1, state.sources().size());
        assertEquals(List.of("goal"), state.missingFields());
        assertThrows(UnsupportedOperationException.class, () -> state.explicit().trainingWeekdays().clear());
        assertThrows(UnsupportedOperationException.class, () -> state.sources().clear());
    }
    @ParameterizedTest @ValueSource(ints = {-1, 0, 2})
    void rejectsUnknownSchema(int schema) {
        assertThrows(IllegalArgumentException.class, () -> new WorkoutTaskState(schema, "wt_test", WorkoutTaskState.Phase.READY,
                WorkoutTaskState.emptyPatch(), Map.of(), List.of(), null));
    }
    @ParameterizedTest @EmptySource @ValueSource(strings = {" ", "明天", "2026-02-30"})
    void rejectsNonAbsoluteOrInvalidSavedDate(String date) {
        assertThrows(RuntimeException.class, () -> state(patch(Map.of(Field.STARTS_ON, date))));
    }
    @Test void rejectsMissingOrExtraProvenance() {
        assertThrows(IllegalArgumentException.class, () -> new WorkoutTaskState(1, "wt_test", WorkoutTaskState.Phase.READY,
                fullPatch(), Map.of(), List.of(), null));
        assertThrows(IllegalArgumentException.class, () -> new WorkoutTaskState(1, "wt_test", WorkoutTaskState.Phase.READY,
                WorkoutTaskState.emptyPatch(), state(fullPatch()).sources(), List.of(), null));
    }
    @Test void rejectsInconsistentPhaseQuestionAndFields() {
        assertThrows(IllegalArgumentException.class, () -> new WorkoutTaskState(1, "wt_test", WorkoutTaskState.Phase.COLLECTING,
                WorkoutTaskState.emptyPatch(), Map.of(), List.of(), "追问"));
        assertThrows(IllegalArgumentException.class, () -> new WorkoutTaskState(1, "wt_test", WorkoutTaskState.Phase.READY,
                WorkoutTaskState.emptyPatch(), Map.of(), List.of("goal"), "追问"));
        assertThrows(IllegalArgumentException.class, () -> state(WorkoutTaskState.emptyPatch(), List.of("goal"), " "));
        assertThrows(IllegalArgumentException.class, () -> state(WorkoutTaskState.emptyPatch(), List.of("goal"), "问".repeat(2001)));
    }
    @ParameterizedTest @MethodSource("invalidContexts")
    void rejectsInvalidTrustedContext(Long user, String conv, String run, String message, int sequence, long version,
            WorkoutTaskState previous) {
        assertThrows(IllegalArgumentException.class, () -> new WorkoutTaskState.Context(user, conv, run, message, sequence, version, previous));
    }
    static Stream<Arguments> invalidContexts() {
        return Stream.of(Arguments.of(null,"c","r","m",1,0,null), Arguments.of(0L,"c","r","m",1,0,null),
                Arguments.of(USER,"","r","m",1,0,null), Arguments.of(USER,"c"," ","m",1,0,null),
                Arguments.of(USER,"c","r","x".repeat(65),1,0,null), Arguments.of(USER,"c","r","m",0,0,null),
                Arguments.of(USER,"c","r","m",1,-1,null), Arguments.of(USER,"c","r","m",1,1,null),
                Arguments.of(USER,"c","r","m",1,0,state(fullPatch())));
    }
}
