package com.jaxon.smart_gym.agent.internal.domain;

import org.springframework.http.HttpStatus;

import com.jaxon.smart_gym.common.exception.BusinessException;

/**
 * 允许的状态转移
 * AgentRunStateMachine
 */
public final class AgentRunStateMachine {

    private AgentRunStateMachine() {
    }

    public static boolean canTransition(
            AgentRunStatus current,
            AgentRunStatus target) {
        if (current == null || target == null) {
            return false;
        }

        return switch (current) {
            case RUNNING ->
                target == AgentRunStatus.COMPLETED
                        || target == AgentRunStatus.WAITING_CONFIRMATION
                        || target == AgentRunStatus.FAILED;
            case WAITING_CONFIRMATION ->
                target == AgentRunStatus.CONFIRMED
                        || target == AgentRunStatus.REJECTED
                        || target == AgentRunStatus.COMPLETED
                        || target == AgentRunStatus.FAILED;
            case COMPLETED, CONFIRMED, REJECTED, FAILED ->
                false;
        };
    }

    public static void assertTransition(
            AgentRunStatus current,
            AgentRunStatus target) {

        if (!canTransition(current, target)) {
            throw new BusinessException(
                    "AGENT_RUN_INVALID_STATE",
                    "Agent Run 状态不允许从 "
                            + current
                            + " 转换为 "
                            + target,
                    HttpStatus.CONFLICT);
        }
    }
}
