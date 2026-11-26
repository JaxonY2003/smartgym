package com.jaxon.smart_gym.agent.internal.gateway;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

import org.springframework.ai.tool.execution.ToolExecutionException;
import org.springframework.http.HttpStatus;

import com.jaxon.smart_gym.agent.internal.service.AgentExecutionLostException;
import com.jaxon.smart_gym.common.exception.BusinessException;

final class AgentQaModelErrors {

    private AgentQaModelErrors() {
    }

    static RuntimeException translate(Throwable error) {

        AgentExecutionLostException lost = find(
                error,
                AgentExecutionLostException.class);

        if (lost != null) {
            return lost;
        }

        BusinessException business = find(
                error,
                BusinessException.class);

        if (business != null) {
            return business;
        }

        if (find(error, ToolExecutionException.class) != null) {

            BusinessException failure = new BusinessException(
                    "AGENT_TOOL_EXECUTION_FAILED",
                    "读取个人数据失败，请稍后重试",
                    HttpStatus.BAD_GATEWAY);

            failure.initCause(error);

            return failure;
        }

        return AgentModelErrors.translate(error);
    }

    private static <T extends Throwable> T find(
            Throwable error,
            Class<T> type) {

        Set<Throwable> visited = Collections.newSetFromMap(
                new IdentityHashMap<>());

        for (Throwable current = error; current != null && visited.add(current); current = current.getCause()) {

            if (type.isInstance(current)) {
                return type.cast(current);
            }
        }

        return null;
    }
}
