package com.jaxon.smart_gym.agent.internal.support;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import com.jaxon.smart_gym.agent.internal.context.FitnessProfileSnapshot;
import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;
import com.jaxon.smart_gym.agent.internal.entity.AgentRun;
import com.jaxon.smart_gym.agent.internal.model.*;

/** Synthetic local-only data shared by profile tool acceptance tests. */
public final class FitnessProfileTestFixtures {
    public static final LocalDate REFERENCE = LocalDate.of(2026, 11, 21);
    private FitnessProfileTestFixtures() { }
    public static AgentToolExecutionContext context(long user, String id) {
        var run = new AgentRun(); run.setId(id); run.setUserId(user); run.setCreatedAt(REFERENCE.atTime(0, 5));
        return AgentToolExecutionContext.from(new AgentTaskExecution(run,
                new AgentExecutionLease(user, id, "private-profile-token-" + id), null));
    }
    public static FitnessProfileSnapshot snapshot(boolean available) {
        return new FitnessProfileSnapshot(REFERENCE, available, available ? "FEMALE" : null,
                available ? 28 : null, available ? new BigDecimal("168") : null,
                new BigDecimal("68.25"), "BODY_METRIC", REFERENCE.atTime(9, 30),
                available ? "BEGINNER" : null, available ? 4 : null, available ? 45 : null,
                available ? List.of("STRENGTH") : List.of(),
                List.of(new HealthCoachContext.HealthConstraintSnapshot("INJURY", "KNEE", "MILD", "private-constraint-marker")),
                true, List.of(new HealthCoachContext.EquipmentSnapshot(2L, "synthetic-dumbbell", 2)));
    }
}
