package com.jaxon.smart_gym.agent.internal.config;

import java.util.List;

import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallLimitBehavior;
import org.springframework.ai.model.tool.ToolCallLimitExceededException;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.execution.DefaultToolExecutionExceptionProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;

import com.jaxon.smart_gym.common.exception.BusinessException;

@Configuration(proxyBeanMethods = false)
public class AgentQaToolConfig {

    @Bean("agentQaToolCallingAdvisor")
    public ToolCallingAdvisor agentQaToolCallingAdvisor() {
        ToolCallingManager delegate = ToolCallingManager.builder()
                .toolExecutionExceptionProcessor(
                        DefaultToolExecutionExceptionProcessor.builder()
                                .alwaysThrow(true)
                                .build())
                .maxCallsPerTool(2)
                .maxTotalToolCalls(2)
                .onLimitExceeded(ToolCallLimitBehavior.THROW)
                .resolutionFallbackEnabled(false)
                .build();

        ToolCallingManager manager = new ToolCallingManager() {

            @Override
            public List<ToolDefinition> resolveToolDefinitions(
                    ToolCallingChatOptions options) {

                return delegate.resolveToolDefinitions(options);
            }

            @Override
            public ToolExecutionResult executeToolCalls(
                    Prompt prompt,
                    ChatResponse response) {

                try {
                    return delegate.executeToolCalls(
                            prompt,
                            response);

                } catch (ToolCallLimitExceededException cause) {

                    BusinessException error = new BusinessException(
                            "AGENT_TOOL_LIMIT_EXCEEDED",
                            "本轮数据查询次数已达上限，请简化问题后重试",
                            HttpStatus.UNPROCESSABLE_CONTENT);

                    error.initCause(cause);

                    throw error;
                }
            }
        };

        return ToolCallingAdvisor.builder()
                .toolCallingManager(manager)
                .build();
    }

}
