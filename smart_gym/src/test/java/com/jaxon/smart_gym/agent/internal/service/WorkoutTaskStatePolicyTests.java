package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;
import static com.jaxon.smart_gym.agent.internal.service.WorkoutTaskTestFixtures.*;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.jaxon.smart_gym.agent.internal.model.*;
import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementPatch.*;

class WorkoutTaskStatePolicyTests {
    @Test
    void ordinaryGenerationStartsNewTaskAfterRevision() {
        var previous = new WorkoutTaskState(1, "revision-task", WorkoutTaskState.Phase.COLLECTING,
                WorkoutTaskState.emptyPatch(), Map.of(), List.of("revision.toDayOfWeek"), "移到哪天？", null,
                new WorkoutRevisionTask(101L, 3, 3, null));
        var actual = WorkoutTaskStatePolicy.accumulate(context(previous), WorkoutTaskState.Action.CONTINUE,
                fullPatch(), DATE);
        assertNotEquals(previous.taskId(), actual.taskId());
        assertEquals(fullPatch(), actual.explicit());
    }

    @ParameterizedTest @EnumSource(Field.class)
    void omittedFieldsRetainTheirValueAndOriginalSource(Field field) {
        var previous = state(fullPatch());
        var actual = WorkoutTaskStatePolicy.accumulate(context(previous), WorkoutTaskState.Action.CONTINUE,
                WorkoutTaskState.emptyPatch(), DATE.plusDays(1));
        assertEquals(WorkoutTaskState.value(previous.explicit(), field), WorkoutTaskState.value(actual.explicit(), field));
        assertEquals(previous.sources().get(field), actual.sources().get(field));
        assertEquals(previous.taskId(), actual.taskId());
    }

    @ParameterizedTest @EnumSource(Field.class)
    void currentAmbiguityRemovesOldValueAndChangesProvenance(Field field) {
        var previous = state(fullPatch());
        var actual = WorkoutTaskStatePolicy.accumulate(context(previous), WorkoutTaskState.Action.CONTINUE,
                patch(Map.of(), field), DATE.plusDays(1));
        assertNull(WorkoutTaskState.value(actual.explicit(), field));
        assertTrue(actual.explicit().unresolvedFields().contains(field));
        assertEquals("run_current", actual.sources().get(field).runId());
        assertEquals(10, actual.sources().get(field).requestSequenceNo());
        assertEquals(DATE.plusDays(1), actual.sources().get(field).referenceDate());
    }

    @ParameterizedTest @EnumSource(Field.class)
    void explicitCurrentValueResolvesOldAmbiguity(Field field) {
        var previous = state(patch(Map.of(), field));
        Object value = WorkoutTaskState.value(fullPatch(), field);
        var actual = WorkoutTaskStatePolicy.accumulate(context(previous), WorkoutTaskState.Action.CONTINUE,
                patch(Map.of(field, value)), DATE);
        assertEquals(value, WorkoutTaskState.value(actual.explicit(), field));
        assertFalse(actual.explicit().unresolvedFields().contains(field));
        assertEquals("run_current", actual.sources().get(field).runId());
    }

    @Test void weekdayEditClearsOlderCountAndItsSource() {
        var actual = WorkoutTaskStatePolicy.accumulate(context(state(fullPatch())), WorkoutTaskState.Action.CONTINUE,
                patch(Map.of(Field.TRAINING_WEEKDAYS, List.of(2, 4))), DATE);
        assertNull(actual.explicit().trainingDaysPerWeek());
        assertFalse(actual.sources().containsKey(Field.TRAINING_DAYS_PER_WEEK));
        assertEquals(List.of(2, 4), actual.explicit().trainingWeekdays());
    }
    @Test void weekdayEditAlsoClearsOlderAmbiguousCount() {
        var actual = WorkoutTaskStatePolicy.accumulate(context(state(patch(Map.of(), Field.TRAINING_DAYS_PER_WEEK))),
                WorkoutTaskState.Action.CONTINUE, patch(Map.of(Field.TRAINING_WEEKDAYS, List.of(1, 3, 5))), DATE);
        assertFalse(actual.explicit().unresolvedFields().contains(Field.TRAINING_DAYS_PER_WEEK));
        assertFalse(actual.sources().containsKey(Field.TRAINING_DAYS_PER_WEEK));
    }
    @Test void explicitConflictingCountIsPreservedForResolverToClarify() {
        var actual = WorkoutTaskStatePolicy.accumulate(context(state(fullPatch())), WorkoutTaskState.Action.CONTINUE,
                patch(Map.of(Field.TRAINING_WEEKDAYS, List.of(1, 3, 5), Field.TRAINING_DAYS_PER_WEEK, 5)), DATE);
        assertEquals(5, actual.explicit().trainingDaysPerWeek());
    }
    @Test void currentAmbiguousCountCannotBeInferredFromCurrentWeekdays() {
        var actual = WorkoutTaskStatePolicy.accumulate(context(state(fullPatch())), WorkoutTaskState.Action.CONTINUE,
                patch(Map.of(Field.TRAINING_WEEKDAYS, List.of(1, 3, 5)), Field.TRAINING_DAYS_PER_WEEK), DATE);
        assertTrue(actual.explicit().unresolvedFields().contains(Field.TRAINING_DAYS_PER_WEEK));
    }
    @Test void explicitlyFlexibleWeekdaysRetainExistingCount() {
        var actual = WorkoutTaskStatePolicy.accumulate(context(state(fullPatch())), WorkoutTaskState.Action.CONTINUE,
                patch(Map.of(Field.TRAINING_WEEKDAYS, List.of())), DATE);
        assertEquals(3, actual.explicit().trainingDaysPerWeek());
        assertEquals(List.of(), actual.explicit().trainingWeekdays());
    }
    @Test void restartCreatesNewIdentityAndRetainsOnlyCurrentFields() {
        var previous = state(fullPatch());
        var actual = WorkoutTaskStatePolicy.accumulate(context(previous), WorkoutTaskState.Action.RESTART,
                patch(Map.of(Field.GOAL, "BODY_SHAPING")), DATE);
        assertNotEquals(previous.taskId(), actual.taskId());
        assertTrue(actual.taskId().startsWith("wt_"));
        assertNull(actual.explicit().maxSessionMinutes());
        assertEquals(Map.of(Field.GOAL, new WorkoutTaskState.FieldSource("run_current", 10, DATE)), actual.sources());
        assertEquals(30, previous.explicit().maxSessionMinutes());
    }
    @Test void initialTurnCreatesIdentityAndDoesNotInventUserFacts() {
        var actual = WorkoutTaskStatePolicy.accumulate(context(null), WorkoutTaskState.Action.CONTINUE,
                WorkoutTaskState.emptyPatch(), DATE);
        assertTrue(actual.taskId().startsWith("wt_"));
        assertEquals(WorkoutTaskState.emptyPatch(), actual.explicit());
        assertTrue(actual.sources().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> actual.sources().clear());
    }
}
