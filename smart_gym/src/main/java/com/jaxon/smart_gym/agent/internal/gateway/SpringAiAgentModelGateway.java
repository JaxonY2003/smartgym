package com.jaxon.smart_gym.agent.internal.gateway;

import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.jaxon.smart_gym.agent.internal.model.AgentChatMessage;
import com.jaxon.smart_gym.agent.internal.model.AgentModelChunk;
import com.jaxon.smart_gym.agent.internal.model.AgentPrompt;
import com.jaxon.smart_gym.common.exception.BusinessException;

import reactor.core.publisher.Flux;

@Service
public class SpringAiAgentModelGateway implements AgentModelGateway {

    // Limit silence between content chunks separately from the complete structured result.
    private static final Duration STREAM_IDLE_TIMEOUT = Duration.ofMinutes(2);
    private static final Duration STRUCTURED_TIMEOUT = Duration.ofMinutes(2);

    private final ChatClient chatClient;

    public SpringAiAgentModelGateway(ChatClient chatClient) {
        this.chatClient = chatClient;
    }

    @Override
    public Flux<AgentModelChunk> stream(AgentPrompt prompt) {

        // 将请求构造也延迟到订阅阶段，同步构造错误和异步模型错误共用同一个出口。
        return Flux.defer(() -> {
            if (prompt == null) {
                return Flux.error(new IllegalArgumentException("AgentPrompt 不能为空"));
            }

            List<Message> history = prompt.history() == null
                    ? List.of()
                    : prompt.history().stream()
                            .filter(this::isValidHistoryMessage)
                            .map(this::toSpringMessage)
                            .toList();

            return chatClient.prompt()
                    .system(prompt.systemPrompt())
                    .messages(history)
                    .user(prompt.userMessage())
                    .stream()
                    .content()
                    // 纯换行、空格也是回答格式的一部分，完整回答是否为空由执行器判断。
                    .filter(content -> content != null && !content.isEmpty())
                    .map(AgentModelChunk::new);
        })
                .timeout(STREAM_IDLE_TIMEOUT)
                .onErrorMap(AgentModelErrors::translate);
    }

    private boolean isValidHistoryMessage(AgentChatMessage message) {
        return message != null
                && message.role() != null
                && hasText(message.content());
    }

    private boolean hasText(String content) {
        return content != null
                && !content.isBlank();
    }

    private Message toSpringMessage(AgentChatMessage message) {
        return switch (message.role()) {
            case USER -> new UserMessage(message.content());
            case ASSISTANT -> new AssistantMessage(message.content());
            default -> new UserMessage(message.content());
        };
    }

    @Override
    public <T> T generateStructured(
            AgentPrompt prompt,
            Class<T> responseType) {

        // 1. 检查调用方传入的参数。
        if (prompt == null) {
            throw new IllegalArgumentException(
                    "AgentPrompt 不能为空");
        }

        if (responseType == null) {
            throw new IllegalArgumentException(
                    "responseType 不能为空");
        }

        if (!hasText(prompt.systemPrompt())) {
            throw new IllegalArgumentException(
                    "systemPrompt 不能为空");
        }

        if (!hasText(prompt.userMessage())) {
            throw new IllegalArgumentException(
                    "userMessage 不能为空");
        }

        // 2. 根据目标类型创建转换器。
        BeanOutputConverter<T> converter = new BeanOutputConverter<>(responseType);

        // 3. 保留原有分类规则，追加目标类型的输出格式要求。
        AgentPrompt structuredPrompt = new AgentPrompt(
                prompt.systemPrompt()
                        + "\n\n"
                        + converter.getFormat(),
                prompt.userMessage(),
                prompt.history(),
                prompt.context());

        // 4. 调用模型，等待整段文本输出完成。
        String rawContent;

        try {
            rawContent = stream(structuredPrompt)
                    .map(AgentModelChunk::content)
                    .collect(Collectors.joining())
                    .timeout(STRUCTURED_TIMEOUT)
                    .block();
        } catch (RuntimeException error) {
            // 保留已有的模型认证、不可用、中断等错误语义，
            // 同时处理这里新增的总超时。
            throw AgentModelErrors.translate(error);
        }

        // 5. 模型没有输出有效内容。
        if (rawContent == null || rawContent.isBlank()) {
            throw invalidStructuredOutput(null);
        }

        // 6. 将完整文本转换为目标 Java 类型。
        T result;

        try {
            result = converter.convert(rawContent);
        } catch (RuntimeException error) {
            // 这里只包围转换过程，因此可以明确认定为输出解析失败。
            throw invalidStructuredOutput(error);
        }

        // 7. 防止模型返回 JSON 字面量 null 等情况。
        if (result == null) {
            throw invalidStructuredOutput(null);
        }

        return result;
    }

    private BusinessException invalidStructuredOutput(
            Throwable cause) {

        BusinessException error = new BusinessException(
                "AGENT_OUTPUT_INVALID",
                "模型返回的数据无法解析，请稍后重试",
                HttpStatus.BAD_GATEWAY);

        if (cause != null) {
            error.initCause(cause);
        }

        return error;
    }
}
