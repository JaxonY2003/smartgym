package com.jaxon.smart_gym.agent.internal.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Service;

import com.jaxon.smart_gym.agent.internal.domain.AgentRunStatus;
import com.jaxon.smart_gym.agent.internal.dto.AgentRunDetailResponse;
import com.jaxon.smart_gym.agent.internal.dto.AgentRunExecutionResponse;
import com.jaxon.smart_gym.common.exception.BusinessException;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class AgentTaskWorker {

    private static final Logger log = LoggerFactory.getLogger(AgentTaskWorker.class);

    private final AgentTaskRunner runner;
    private final AgentRunOrchestrator orchestrator;
    private final AgentRunService runs;

    public void execute(
            Long userId,
            String runId,
            AgentRunEventSink events,
            Runnable closeEvents) {

        try {
            AgentRunExecutionResponse response = runner.run(
                    runId,
                    execution -> orchestrator.executeStarted(execution, events));

            if (response == null) {
                sendReused(userId, runId, events);
                return;
            }

            if (response.status() == AgentRunStatus.WAITING_CONFIRMATION) {
                var detail = response.detail();

                events.send(
                        "plan_preview",
                        new AgentRunEventSink.PlanPreview(
                                response.runId(),
                                detail.draftType(),
                                true,
                                detail.draft(),
                                detail.draftExpiresAt()));

                events.send(
                        "token",
                        new AgentRunEventSink.Token(
                                response.runId(),
                                response.content()));
            }

            sendToolSnapshot(response.detail(), events);
            if (response.detail() != null && !response.detail().sources().isEmpty()) {
                events.send("source", new AgentRunEventSink.Source(
                        response.runId(), response.detail().sources()));
            }

            events.send(
                    "done",
                    new AgentRunEventSink.Done(
                            response.runId(),
                            response.assistantMessageId(),
                            response.status(),
                            new AgentRunEventSink.Usage(0, 0)));

        } catch (AgentExecutionLostException lost) {
            sendReused(userId, runId, events);

        } catch (BusinessException error) {
            sendStoredToolSnapshot(userId, runId, events);
            events.send(
                    "error",
                    new AgentRunEventSink.Failure(
                            runId,
                            error.getCode(),
                            error.getMessage()));

        } catch (RuntimeException error) {
            log.error(
                    "Unexpected Agent task error, runId={}",
                    runId,
                    error);
            sendStoredToolSnapshot(userId, runId, events);

            events.send(
                    "error",
                    new AgentRunEventSink.Failure(
                            runId,
                            "AGENT_EXECUTION_FAILED",
                            "Agent 执行失败，请查询任务状态"));

        } finally {
            closeEvents.run();
        }
    }

    private void sendToolSnapshot(
            AgentRunDetailResponse detail,
            AgentRunEventSink events) {

        if (detail == null) {
            return;
        }

        for (var call : detail.toolCalls()) {
            events.toolCall(call);
        }
    }

    private void sendStoredToolSnapshot(
            Long userId,
            String runId,
            AgentRunEventSink events) {

        try {
            sendToolSnapshot(
                    runs.getDetail(userId, runId),
                    events);
        } catch (RuntimeException error) {
            log.warn(
                    "Unable to send final tool snapshot, runId={}",
                    runId);
        }
    }

    private void sendReused(
            Long userId,
            String runId,
            AgentRunEventSink events) {
        try {
            var detail = runs.getDetail(userId, runId);

            events.send(
                    "run_reused",
                    new AgentRunEventSink.RunReused(
                            runId,
                            detail.status()));
        } catch (RuntimeException error) {
            log.warn(
                    "Unable to recover Agent task status, runId={}",
                    runId,
                    error);

            events.send(
                    "error",
                    new AgentRunEventSink.Failure(
                            runId,
                            "AGENT_EXECUTION_FAILED",
                            "暂时无法恢复任务状态，请稍后刷新会话"));
        }
    }

}
