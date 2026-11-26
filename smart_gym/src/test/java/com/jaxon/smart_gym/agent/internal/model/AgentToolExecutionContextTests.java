package com.jaxon.smart_gym.agent.internal.model;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDate;
import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.jaxon.smart_gym.agent.internal.entity.AgentRun;

class AgentToolExecutionContextTests {

    @Test
    void copiesTheBoundServerIdentityAndPersistedUtcDate() {
        var context = AgentToolExecutionContext.from(execution());
        assertEquals(1001L, context.userId());
        assertEquals("run-context", context.runId());
        assertEquals("private-execution-token", context.executionToken());
        assertEquals(LocalDate.of(2026, 11, 20), context.referenceDateUtc());
    }

    @Test
    void rejectsMissingExecution() {
        assertThrows(IllegalStateException.class, () -> AgentToolExecutionContext.from(null));
    }

    @Test
    void rejectsMissingRun() {
        assertThrows(IllegalStateException.class, () -> AgentToolExecutionContext.from(
                new AgentTaskExecution(null, execution().lease(), null)));
    }

    @Test
    void rejectsMissingLease() {
        assertThrows(IllegalStateException.class, () -> AgentToolExecutionContext.from(
                new AgentTaskExecution(execution().run(), null, null)));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(longs = {0, -1, Long.MIN_VALUE})
    void rejectsInvalidLeaseUser(Long userId) {
        var execution = execution();
        execution.run().setUserId(userId);
        assertThrows(IllegalStateException.class, () -> AgentToolExecutionContext.from(
                new AgentTaskExecution(execution.run(),
                        new AgentExecutionLease(userId, "run-context", "private-execution-token"), null)));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t\n"})
    void rejectsMissingRunId(String runId) {
        var execution = execution();
        execution.run().setId(runId);
        assertThrows(IllegalStateException.class, () -> AgentToolExecutionContext.from(execution));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t\n"})
    void rejectsMissingLeaseRunId(String runId) {
        var execution = execution();
        assertThrows(IllegalStateException.class, () -> AgentToolExecutionContext.from(
                new AgentTaskExecution(execution.run(),
                        new AgentExecutionLease(1001L, runId, "private-execution-token"), null)));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t\n"})
    void rejectsMissingTokenWithoutPuttingItInTheError(String token) {
        var execution = execution();
        var error = assertThrows(IllegalStateException.class, () -> AgentToolExecutionContext.from(
                new AgentTaskExecution(execution.run(),
                        new AgentExecutionLease(1001L, "run-context", token), null)));
        assertFalse(error.getMessage().contains("private-execution-token"));
    }

    @Test
    void rejectsUserMismatch() {
        var execution = execution();
        execution.run().setUserId(2002L);
        assertThrows(IllegalStateException.class, () -> AgentToolExecutionContext.from(execution));
    }

    @Test
    void rejectsMissingRunOwner() {
        var execution = execution();
        execution.run().setUserId(null);
        assertThrows(IllegalStateException.class, () -> AgentToolExecutionContext.from(execution));
    }

    @Test
    void rejectsRunMismatch() {
        var execution = execution();
        execution.run().setId("another-run");
        assertThrows(IllegalStateException.class, () -> AgentToolExecutionContext.from(execution));
    }

    @Test
    void rejectsMissingPersistedCreationTime() {
        var execution = execution();
        execution.run().setCreatedAt(null);
        assertThrows(IllegalStateException.class, () -> AgentToolExecutionContext.from(execution));
    }

    @Test
    void remainsASnapshotWhenTheMutableRunChangesAndExecutionIsRestoredAfterMidnight() {
        var execution = execution();
        var before = AgentToolExecutionContext.from(execution);
        // A restored execution uses the original persisted creation date, not the worker's current date.
        var restored = AgentToolExecutionContext.from(new AgentTaskExecution(
                execution.run(), execution.lease(), null));
        assertEquals(before.referenceDateUtc(), restored.referenceDateUtc());

        execution.run().setUserId(2002L);
        execution.run().setId("changed-run");
        execution.run().setCreatedAt(LocalDateTime.of(2026, 11, 21, 0, 1));
        assertEquals(1001L, before.userId());
        assertEquals("run-context", before.runId());
        assertEquals("private-execution-token", before.executionToken());
        assertEquals(LocalDate.of(2026, 11, 20), before.referenceDateUtc());
    }

    @Test
    void stringRepresentationRedactsTheActualExecutionToken() {
        var context = AgentToolExecutionContext.from(execution());
        assertFalse(context.toString().contains(context.executionToken()));
        assertTrue(context.toString().contains("executionToken=<redacted>"));
    }

    private AgentTaskExecution execution() {
        var run = new AgentRun();
        run.setId("run-context");
        run.setUserId(1001L);
        run.setCreatedAt(LocalDateTime.of(2026, 11, 20, 23, 59, 59));
        return new AgentTaskExecution(run,
                new AgentExecutionLease(1001L, "run-context", "private-execution-token"), null);
    }
}
