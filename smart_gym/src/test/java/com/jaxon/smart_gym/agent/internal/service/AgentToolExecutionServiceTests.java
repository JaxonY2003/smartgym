package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import com.jaxon.smart_gym.agent.internal.entity.AgentRun;
import com.jaxon.smart_gym.agent.internal.model.AgentExecutionLease;
import com.jaxon.smart_gym.agent.internal.model.AgentTaskExecution;
import com.jaxon.smart_gym.agent.internal.model.AgentToolExecutionContext;

class AgentToolExecutionServiceTests {

    private final AgentExecutionGuard guard = mock(AgentExecutionGuard.class);
    private final AgentToolExecutionService service = new AgentToolExecutionService(guard);

    @Test
    void forwardsTheBoundIdentityAndTokenToTheExistingGuard() {
        var context = context();
        service.verifyLease(context);
        verify(guard).lock(context.userId(), context.runId(), context.executionToken());
        verifyNoMoreInteractions(guard);
    }

    @Test
    void missingContextNeverReachesTheGuard() {
        assertThrows(IllegalStateException.class, () -> service.verifyLease(null));
        verifyNoInteractions(guard);
    }

    @Test
    void preservesLeaseLossAsTheSameControlException() {
        var failure = new AgentExecutionLostException("run-gate");
        doThrow(failure).when(guard).lock(1001L, "run-gate", "gate-token");
        assertSame(failure, assertThrows(AgentExecutionLostException.class,
                () -> service.verifyLease(context())));
    }

    @Test
    void preservesDatabaseFailureInsteadOfReportingAValidLease() {
        var failure = new DataAccessResourceFailureException("test database unavailable");
        doThrow(failure).when(guard).lock(1001L, "run-gate", "gate-token");
        assertSame(failure, assertThrows(DataAccessResourceFailureException.class,
                () -> service.verifyLease(context())));
    }

    private AgentToolExecutionContext context() {
        var run = new AgentRun();
        run.setId("run-gate");
        run.setUserId(1001L);
        run.setCreatedAt(LocalDateTime.of(2026, 11, 20, 23, 59));
        return AgentToolExecutionContext.from(new AgentTaskExecution(run,
                new AgentExecutionLease(1001L, "run-gate", "gate-token"), null));
    }
}
