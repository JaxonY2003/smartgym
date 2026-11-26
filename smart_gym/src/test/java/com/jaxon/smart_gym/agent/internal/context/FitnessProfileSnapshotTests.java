package com.jaxon.smart_gym.agent.internal.context;

import static org.junit.jupiter.api.Assertions.*;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;

class FitnessProfileSnapshotTests {
    @Test void nullCollectionsAreNormalizedWithoutInventingNumbers() {
        var result = snapshot(null, null, null);
        assertEquals(List.of(), result.goals()); assertEquals(List.of(), result.healthConstraints());
        assertEquals(List.of(), result.availableEquipment()); assertNull(result.weightKg()); assertNull(result.weeklyTrainingDays());
    }
    @Test void inputCollectionsAreCopiedAndResultsCannotBeModified() {
        var goals = new ArrayList<>(List.of("STRENGTH"));
        var constraints = new ArrayList<>(List.of(new HealthCoachContext.HealthConstraintSnapshot("INJURY", "KNEE", "MILD", "test")));
        var equipment = new ArrayList<>(List.of(new HealthCoachContext.EquipmentSnapshot(2L, "哑铃", 2)));
        var result = snapshot(goals, constraints, equipment);
        goals.clear(); constraints.clear(); equipment.clear();
        assertEquals(1, result.goals().size()); assertEquals(1, result.healthConstraints().size()); assertEquals(1, result.availableEquipment().size());
        assertThrows(UnsupportedOperationException.class, () -> result.goals().clear());
        assertThrows(UnsupportedOperationException.class, () -> result.healthConstraints().clear());
        assertThrows(UnsupportedOperationException.class, () -> result.availableEquipment().clear());
    }
    @Test void referenceDateCannotBeMissing() {
        assertThrows(NullPointerException.class, () -> new FitnessProfileSnapshot(null, false, null, null, null, null,
                "UNAVAILABLE", null, null, null, null, null, null, false, null));
    }
    private FitnessProfileSnapshot snapshot(List<String> goals, List<HealthCoachContext.HealthConstraintSnapshot> limits,
            List<HealthCoachContext.EquipmentSnapshot> equipment) {
        return new FitnessProfileSnapshot(LocalDate.of(2026, 11, 22), false, null, null, null, null,
                "UNAVAILABLE", null, null, null, null, goals, limits, false, equipment);
    }
}
