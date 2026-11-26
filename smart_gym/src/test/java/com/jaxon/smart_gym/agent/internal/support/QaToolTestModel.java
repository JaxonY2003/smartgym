package com.jaxon.smart_gym.agent.internal.support;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.stream.IntStream;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.jaxon.smart_gym.agent.internal.tool.RecentWorkoutTools;
import reactor.core.publisher.Flux;

/** Local model protocol fixture. Never creates an SDK client or sends network requests. */
public final class QaToolTestModel implements ChatModel {
    public final List<Prompt> prompts = new CopyOnWriteArrayList<>();
    public volatile Function<Prompt, Flux<ChatResponse>> handler = p -> {
        throw new AssertionError("Configure the local model before invoking it");
    };

    @Override
    public ChatOptions getOptions() {
        return ToolCallingChatOptions.builder().build();
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        throw new AssertionError("This fixture accepts streaming requests only");
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        return Flux.defer(() -> {
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                throw new AssertionError("Model calls must not hold a database transaction");
            }
            prompts.add(prompt);
            return handler.apply(prompt);
        });
    }

    public static ChatResponse text(String content) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(content))));
    }

    public static ChatResponse tool(String arguments) {
        return tools(RecentWorkoutTools.TOOL_NAME, arguments, 1);
    }

    public static ChatResponse tools(String name, String arguments, int count) {
        var calls = IntStream.range(0, count)
                .mapToObj(i -> new AssistantMessage.ToolCall("local_call_" + i, "function", name, arguments))
                .toList();
        return new ChatResponse(List.of(new Generation(
                AssistantMessage.builder().content("").toolCalls(calls).build())));
    }

    public static List<ToolResponseMessage.ToolResponse> responses(Prompt prompt) {
        return prompt.getInstructions().stream()
                .filter(ToolResponseMessage.class::isInstance)
                .map(ToolResponseMessage.class::cast)
                .flatMap(message -> message.getResponses().stream())
                .toList();
    }
}
