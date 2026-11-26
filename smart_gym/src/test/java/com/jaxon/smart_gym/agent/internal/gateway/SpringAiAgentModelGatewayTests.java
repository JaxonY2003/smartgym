package com.jaxon.smart_gym.agent.internal.gateway;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.http.HttpStatus;

import com.jaxon.smart_gym.agent.internal.domain.AgentMessageRole;
import com.jaxon.smart_gym.agent.internal.model.AgentChatMessage;
import com.jaxon.smart_gym.agent.internal.model.AgentModelChunk;
import com.jaxon.smart_gym.agent.internal.model.AgentPrompt;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.openai.core.http.Headers;
import com.openai.errors.BadRequestException;
import com.openai.models.ErrorObject;

import reactor.core.publisher.Flux;

/** Exercises the real ChatClient; only the external model is replaced. */
class SpringAiAgentModelGatewayTests {
    private static final Duration TEST_WAIT = Duration.ofSeconds(5);

    @Test
    void sendsSystemHistoryAndCurrentUserToTheModelInOrder() {
        var model = new RecordingChatModel(() -> responses("模型回复"));
        var gateway = gateway(model);
        var prompt = new AgentPrompt("你是健康教练", "今天怎么练？", List.of(
                new AgentChatMessage(AgentMessageRole.USER, "我想增肌"),
                new AgentChatMessage(AgentMessageRole.ASSISTANT, "每周可以训练几天？")), null);

        Flux<AgentModelChunk> stream = gateway.stream(prompt);
        assertTrue(model.prompts.isEmpty(), "Constructing the stream must not call the model");
        assertEquals(List.of(new AgentModelChunk("模型回复")), stream.collectList().block(TEST_WAIT));

        assertEquals(1, model.prompts.size());
        List<Message> messages = model.prompts.getFirst().getInstructions();
        assertEquals(List.of(MessageType.SYSTEM, MessageType.USER, MessageType.ASSISTANT, MessageType.USER),
                messages.stream().map(Message::getMessageType).toList());
        assertEquals(List.of("你是健康教练", "我想增肌", "每周可以训练几天？", "今天怎么练？"),
                messages.stream().map(Message::getText).toList());
    }

    @Test
    void acceptsNullHistoryWithoutLosingTheCurrentUserMessage() {
        var model = new RecordingChatModel(() -> responses("回复"));
        var prompt = new AgentPrompt("系统提示", "当前问题", null, null);

        gateway(model).stream(prompt).collectList().block(TEST_WAIT);

        List<Message> messages = model.prompts.getFirst().getInstructions();
        assertEquals(List.of(MessageType.SYSTEM, MessageType.USER),
                messages.stream().map(Message::getMessageType).toList());
        assertEquals(List.of("系统提示", "当前问题"), messages.stream().map(Message::getText).toList());
    }

    @Test
    void skipsIncompleteHistoryEntriesAndKeepsValidRolesAndOrder() {
        var model = new RecordingChatModel(() -> responses("回复"));
        var history = Arrays.asList(
                (AgentChatMessage) null,
                new AgentChatMessage(null, "没有角色"),
                new AgentChatMessage(AgentMessageRole.USER, null),
                new AgentChatMessage(AgentMessageRole.ASSISTANT, " \n"),
                new AgentChatMessage(AgentMessageRole.USER, "有效的历史问题"),
                new AgentChatMessage(AgentMessageRole.ASSISTANT, "有效的历史回复"));

        gateway(model).stream(new AgentPrompt("系统提示", "当前问题", history, null))
                .collectList().block(TEST_WAIT);

        List<Message> messages = model.prompts.getFirst().getInstructions();
        assertEquals(List.of("系统提示", "有效的历史问题", "有效的历史回复", "当前问题"),
                messages.stream().map(Message::getText).toList());
        assertEquals(List.of(MessageType.SYSTEM, MessageType.USER, MessageType.ASSISTANT, MessageType.USER),
                messages.stream().map(Message::getMessageType).toList());
    }

    @Test
    void preservesWhitespaceChunksAndDropsOnlyEmptyContent() {
        var model = new RecordingChatModel(() -> responses("第一段", "", "\n\n", " ", "第二段"));

        List<AgentModelChunk> chunks = gateway(model).stream(prompt()).collectList().block(TEST_WAIT);

        assertNotNull(chunks);
        assertEquals(List.of("第一段", "\n\n", " ", "第二段"),
                chunks.stream().map(AgentModelChunk::content).toList());
    }

    @Test
    void leavesEmptyStreamValidationToTheOrchestrator() {
        var model = new RecordingChatModel(Flux::empty);

        assertEquals(List.of(), gateway(model).stream(prompt()).collectList().block(TEST_WAIT));
    }

    @Test
    void translatesErrorsEmittedAfterSubscription() {
        var model = new RecordingChatModel(() -> Flux.error(new IOException("private provider detail")));

        BusinessException error = assertThrows(BusinessException.class,
                () -> gateway(model).stream(prompt()).collectList().block(TEST_WAIT));

        assertEquals("MODEL_UNAVAILABLE", error.getCode());
        assertEquals(HttpStatus.BAD_GATEWAY, error.getStatus());
        assertFalse(error.getMessage().contains("private provider detail"));
    }

    @Test
    void translatesSynchronousModelInvocationErrorsThroughTheSameBoundary() {
        var model = new RecordingChatModel(() -> {
            throw new IllegalStateException(new IOException("private provider detail"));
        });

        BusinessException error = assertThrows(BusinessException.class,
                () -> gateway(model).stream(prompt()).collectList().block(TEST_WAIT));

        assertEquals("MODEL_UNAVAILABLE", error.getCode());
        assertEquals(HttpStatus.BAD_GATEWAY, error.getStatus());
        assertFalse(error.getMessage().contains("private provider detail"));
    }

    @Test
    void quotaExhaustionReachesTheStreamAsAnActionableBusinessError() {
        var model = new RecordingChatModel(() -> Flux.error(quotaError()));

        BusinessException error = assertThrows(BusinessException.class,
                () -> gateway(model).stream(prompt()).collectList().block(TEST_WAIT));

        assertQuotaError(error);
        assertEquals(1, model.prompts.size(), "The gateway must not retry an exhausted account");
    }

    @Test
    void intentStyleStructuredCallPreservesQuotaErrorInsteadOfReportingInvalidOutput() {
        var model = new RecordingChatModel(() -> Flux.error(quotaError()));

        BusinessException error = assertThrows(BusinessException.class,
                () -> gateway(model).generateStructured(prompt(), StructuredResult.class));

        assertQuotaError(error);
        assertEquals(1, model.prompts.size());
    }

    private static BadRequestException quotaError() {
        return BadRequestException.builder().headers(Headers.builder().build())
                .error(ErrorObject.builder()
                        .message("You have insufficient credits to make this request. Please purchase more credits to continue using the service.")
                        .code((String) null).param((String) null).type("invalid_request_error").build())
                .build();
    }

    private static void assertQuotaError(BusinessException error) {
        assertEquals("MODEL_QUOTA_EXHAUSTED", error.getCode());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, error.getStatus());
        assertEquals("智能服务额度不足，请联系管理员处理", error.getMessage());
    }

    record StructuredResult(String intent) {
    }

    private static SpringAiAgentModelGateway gateway(RecordingChatModel model) {
        return new SpringAiAgentModelGateway(ChatClient.create(model));
    }

    private static AgentPrompt prompt() {
        return new AgentPrompt("你是健康教练", "给我一个训练建议", List.of(), null);
    }

    private static Flux<ChatResponse> responses(String... chunks) {
        return Flux.fromArray(chunks)
                .map(content -> new ChatResponse(List.of(new Generation(new AssistantMessage(content)))));
    }

    private static final class RecordingChatModel implements ChatModel {
        private final List<Prompt> prompts = new ArrayList<>();
        private final Supplier<Flux<ChatResponse>> responses;

        private RecordingChatModel(Supplier<Flux<ChatResponse>> responses) {
            this.responses = responses;
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            throw new AssertionError("Gateway must use the streaming model API");
        }

        @Override
        public Flux<ChatResponse> stream(Prompt prompt) {
            prompts.add(prompt);
            return responses.get();
        }
    }
}
