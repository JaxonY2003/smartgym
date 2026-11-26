package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.jaxon.smart_gym.agent.internal.entity.AgentRun;
import com.jaxon.smart_gym.agent.internal.entity.AgentRunTask;
import com.jaxon.smart_gym.agent.internal.mapper.AgentRunMapper;
import com.jaxon.smart_gym.agent.internal.mapper.AgentRunTaskMapper;

class AgentTaskServiceTests {
    /** 独立验证已终结 Run 的分支；真实 claim SQL 另由 MySQL 集成测试验证。 */
    @ParameterizedTest
    @ValueSource(strings = {"COMPLETED", "WAITING_CONFIRMATION", "CONFIRMED", "REJECTED", "FAILED"})
    void claimForFinishedRunUsesSchemaSupportedTerminalTaskState(String status) {
        var mapper = mock(AgentRunTaskMapper.class);
        var runs = mock(AgentRunMapper.class);
        var task = new AgentRunTask();
        task.setRunId("run-final");
        task.setUserId(1L);
        task.setExecutionToken("claim-token");
        var run = new AgentRun();
        run.setStatus(status);
        when(mapper.claim(eq("run-final"), anyString(), eq(60))).thenReturn(1);
        when(mapper.selectById("run-final")).thenReturn(task);
        when(runs.selectOwnedForUpdate(1L, "run-final")).thenReturn(run);
        when(mapper.finish(anyString(), anyLong(), anyString(), anyString())).thenReturn(1);
        var service = new AgentTaskService(mapper, runs, mock(AgentRunService.class), mock(AgentTaskSnapshotCodec.class), mock(com.jaxon.smart_gym.agent.internal.mapper.AgentToolCallMapper.class));
        assertNull(service.tryClaim("run-final"));
        verify(mapper).finish("run-final", 1L, "claim-token", status.equals("FAILED") ? "FAILED" : "SUCCEEDED");
    }
}
