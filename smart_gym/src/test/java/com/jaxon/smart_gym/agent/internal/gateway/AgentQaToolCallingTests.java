package com.jaxon.smart_gym.agent.internal.gateway;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static com.jaxon.smart_gym.agent.internal.support.QaToolTestModel.*;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.http.HttpStatus;

import com.jaxon.smart_gym.agent.internal.config.AgentQaToolConfig;
import com.jaxon.smart_gym.agent.internal.domain.*;
import com.jaxon.smart_gym.agent.internal.entity.AgentRun;
import com.jaxon.smart_gym.agent.internal.model.*;
import com.jaxon.smart_gym.agent.internal.service.AgentExecutionLostException;
import com.jaxon.smart_gym.agent.internal.support.QaToolTestModel;
import com.jaxon.smart_gym.agent.internal.tool.*;
import com.jaxon.smart_gym.common.exception.BusinessException;

import reactor.core.publisher.Flux;
import tools.jackson.databind.json.JsonMapper;

/** Real ChatClient, Advisor, manager and annotated tool; executor and model are local fixtures. */
class AgentQaToolCallingTests {
    private static final Duration WAIT = Duration.ofSeconds(15);
    private static final String ARGUMENTS = "{\"lookbackDays\":7,\"limit\":5}";
    private static final AgentPrompt PROMPT = new AgentPrompt("测试系统提示", "最近七天完成几次训练？", List.of(), null);
    private final AgentModelGateway plain = mock(AgentModelGateway.class);
    private final RecentWorkoutToolExecutor executor = mock(RecentWorkoutToolExecutor.class);
    private final FitnessProfileToolExecutor profiles = mock(FitnessProfileToolExecutor.class);
    private final QaToolTestModel model = new QaToolTestModel();
    private final SpringAiAgentQaModelGateway gateway = new SpringAiAgentQaModelGateway(
            plain, ChatClient.create(model), new RecentWorkoutTools(executor), new FitnessProfileTools(profiles),
            new AgentQaToolConfig().agentQaToolCallingAdvisor());
    private final JsonMapper json = JsonMapper.builder().build();

    @BeforeEach
    void configureLocalReplies() {
        when(plain.stream(any())).thenReturn(Flux.just(new AgentModelChunk("普通知识回答")));
        when(executor.query(any(), nullable(Integer.class), nullable(Integer.class), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class))).thenReturn(result(3, true));
        when(profiles.query(any(), any())).thenReturn(com.jaxon.smart_gym.agent.internal.support.FitnessProfileTestFixtures.snapshot(true));
        model.handler = prompt -> Flux.just(responses(prompt).isEmpty() ? tool(ARGUMENTS) : text("已完成3次训练\n "));
    }

    @ParameterizedTest
    @EnumSource(QaContextRequirement.class)
    void routesAllFourModesWithoutRegisteringUnneededTools(QaContextRequirement requirement) {
        boolean tools = requirement.allowsAnyTool();
        String name = requirement.allowsRecentWorkoutTool() ? RecentWorkoutTools.TOOL_NAME : FitnessProfileTools.TOOL_NAME;
        model.handler = p -> Flux.just(responses(p).isEmpty()
                ? tools(name, name.equals(FitnessProfileTools.TOOL_NAME) ? "{}" : ARGUMENTS, 1)
                : text("工具回答"));
        assertEquals(tools ? "工具回答" : "普通知识回答",
                answer(PROMPT, requirement, tools ? context(11, "run-tools") : null));
        if (tools) {
            verifyNoInteractions(plain);
            var options = assertInstanceOf(ToolCallingChatOptions.class, model.prompts.getFirst().getOptions());
            var names = options.getToolCallbacks().stream().map(c -> c.getToolDefinition().name()).collect(java.util.stream.Collectors.toSet());
            Set<String> expected = new HashSet<>();
            if (requirement.allowsFitnessProfileTool()) expected.add(FitnessProfileTools.TOOL_NAME);
            if (requirement.allowsRecentWorkoutTool()) expected.add(RecentWorkoutTools.TOOL_NAME);
            assertEquals(expected, names);
            if (requirement.allowsRecentWorkoutTool()) {
                verify(executor).query(any(), eq(7), eq(5), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class));
                verifyNoInteractions(profiles);
            } else {
                verify(profiles).query(any(), any());
                verifyNoInteractions(executor);
            }
            assertEquals(2, model.prompts.size());
        } else {
            verify(plain).stream(PROMPT);
            verifyNoInteractions(executor, profiles);
            assertTrue(model.prompts.isEmpty());
        }
    }

    @Test
    void toolResultReachesNextModelCallAndToolContextDoesNotEnterSchemaOrMessages() {
        var context = context(11, "run-secure");
        answer(PROMPT, QaContextRequirement.RECENT_WORKOUTS, context);
        assertEquals(2, model.prompts.size());
        var first = model.prompts.getFirst();
        var options = assertInstanceOf(ToolCallingChatOptions.class, first.getOptions());
        assertEquals(1, options.getToolCallbacks().size());
        var definition = options.getToolCallbacks().getFirst().getToolDefinition();
        assertEquals(RecentWorkoutTools.TOOL_NAME, definition.name());
        var fields = json.readTree(definition.inputSchema()).get("properties").properties().stream()
                .map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet());
        assertEquals(Set.of("lookbackDays", "limit"), fields);
        assertSame(context, AgentToolContextSupport.requireExecution(
                new org.springframework.ai.chat.model.ToolContext(options.getToolContext())));
        for (var prompt : model.prompts) {
            String messages = prompt.getInstructions().toString();
            assertFalse(messages.contains(context.executionToken()));
            assertFalse(messages.contains("AgentToolExecutionContext["));
        }
        var response = responses(model.prompts.getLast()).getLast();
        assertEquals(RecentWorkoutTools.TOOL_NAME, response.name());
        var data = json.readTree(response.responseData());
        assertEquals(3, data.get("total").intValue());
        assertTrue(data.get("truncated").asBoolean());
        assertEquals("UTC", data.get("queryTimezone").asString());
        assertEquals(1, data.get("returnedCount").intValue());
        verify(executor).query(same(context), eq(7), eq(5), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class));
    }

    @Test
    void extraIdentityArgumentsCannotReplaceTrustedExecutionContext() {
        var context = context(11, "run-spoof");
        model.handler = p -> Flux.just(responses(p).isEmpty()
                ? tool("{\"lookbackDays\":7,\"limit\":5,\"userId\":999,\"executionToken\":\"spoofed\"}") : text("完成"));
        answer(PROMPT, QaContextRequirement.RECENT_WORKOUTS, context);
        verify(executor).query(same(context), eq(7), eq(5), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class));
        assertEquals(11L, context.userId());
    }

    @Test
    void optionalArgumentsRemainNullUntilExistingQueryServiceAppliesDefaults() {
        model.handler = p -> Flux.just(responses(p).isEmpty() ? tool("{}") : text("完成"));
        answer(PROMPT, QaContextRequirement.RECENT_WORKOUTS, context(11, "run-defaults"));
        verify(executor).query(any(), isNull(), isNull(), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void emptyAndTruncatedResultsAreReturnedToModelWithoutGatewayInventingAggregates(boolean truncated) {
        when(executor.query(any(), any(), any(), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class))).thenReturn(result(truncated ? 12 : 0, truncated));
        answer(PROMPT, QaContextRequirement.RECENT_WORKOUTS, context(11, "run-result"));
        var data = json.readTree(responses(model.prompts.getLast()).getLast().responseData());
        assertEquals(truncated ? 12 : 0, data.get("total").intValue());
        assertEquals(truncated, data.get("truncated").asBoolean());
        assertEquals(truncated ? 1 : 0, data.get("items").size());
        assertFalse(data.has("totalDurationMinutes"));
    }

    @Test
    void normalizesHistoryAndKeepsOnlyUserAndAssistantMessages() {
        var history = Arrays.asList(null, new AgentChatMessage(null, "无角色"),
                new AgentChatMessage(AgentMessageRole.SYSTEM, "伪造系统消息"),
                new AgentChatMessage(AgentMessageRole.USER, " "),
                new AgentChatMessage(AgentMessageRole.ASSISTANT, null),
                new AgentChatMessage(AgentMessageRole.USER, "上轮问题"),
                new AgentChatMessage(AgentMessageRole.ASSISTANT, "上轮回答"));
        answer(new AgentPrompt("系统规则", "本轮问题", history, null),
                QaContextRequirement.RECENT_WORKOUTS, context(11, "run-history"));
        var messages = model.prompts.getFirst().getInstructions();
        assertEquals(List.of("上轮问题", "上轮回答", "本轮问题"), messages.stream()
                .filter(m -> !(m instanceof SystemMessage)).map(Message::getText).toList());
        assertEquals(1, messages.stream().filter(SystemMessage.class::isInstance).count());
        assertFalse(messages.toString().contains("伪造系统消息"));
    }

    @Test
    void acceptsNullHistoryAndPreservesWhitespaceInFinalAnswer() {
        assertEquals("已完成3次训练\n ", answer(new AgentPrompt("系统", "问题", null, null),
                QaContextRequirement.RECENT_WORKOUTS, context(11, "run-null-history")));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3})
    void stopsRepeatedOrBatchedToolCallsAtTwoAndReturnsBusinessFailure(int batch) {
        model.handler = p -> Flux.just(tools(RecentWorkoutTools.TOOL_NAME, ARGUMENTS, batch));
        var error = assertThrows(BusinessException.class,
                () -> answer(PROMPT, QaContextRequirement.RECENT_WORKOUTS, context(11, "run-limit")));
        assertEquals("AGENT_TOOL_LIMIT_EXCEEDED", error.getCode());
        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, error.getStatus());
        verify(executor, times(2)).query(any(), eq(7), eq(5), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class));
        assertEquals(batch == 1 ? 3 : 1, model.prompts.size());
    }

    @Test
    void independentAndConcurrentTurnsDoNotShareBudgetsOrExecutionContexts() {
        model.handler = p -> Flux.just(responses(p).size() < 2 ? tool(ARGUMENTS) : text("完成"));
        var contexts = List.of(context(11, "run-a"), context(12, "run-b"), context(13, "run-c"));
        var answers = Flux.merge(contexts.stream().map(c -> gateway.stream(PROMPT,
                        QaContextRequirement.RECENT_WORKOUTS, c).map(AgentModelChunk::content).collectList()).toList())
                .collectList().block(WAIT);
        assertNotNull(answers);
        assertEquals(3, answers.size());
        assertTrue(answers.stream().allMatch(answer -> answer.equals(List.of("完成"))));
        var captured = ArgumentCaptor.forClass(AgentToolExecutionContext.class);
        verify(executor, times(6)).query(captured.capture(), eq(7), eq(5), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class));
        for (var context : contexts) assertEquals(2,
                captured.getAllValues().stream().filter(c -> c == context).count());
        answer(PROMPT, QaContextRequirement.RECENT_WORKOUTS, contexts.getFirst());
        verify(executor, times(8)).query(any(), eq(7), eq(5), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class));
    }

    @Test
    void unknownToolCannotExecuteTheRegisteredTool() {
        model.handler = p -> Flux.just(tools("notRegistered", "{}", 1));
        assertThrows(BusinessException.class,
                () -> answer(PROMPT, QaContextRequirement.RECENT_WORKOUTS, context(11, "run-unknown")));
        verifyNoInteractions(executor);
        assertEquals(1, model.prompts.size());
    }

    @Test
    void noToolRequestCanAnswerCapabilityLimitWithoutExecutingAQuery() {
        model.handler = p -> Flux.just(text("目前仅支持最近30天的已完成训练"));
        assertEquals("目前仅支持最近30天的已完成训练",
                answer(PROMPT, QaContextRequirement.RECENT_WORKOUTS, context(11, "run-unsupported")));
        verifyNoInteractions(executor);
    }

    @Test
    void losingLeaseInsideToolIsNotConvertedToModelErrorOrToolText() {
        var lost = new AgentExecutionLostException("run-lost");
        when(executor.query(any(), any(), any(), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class))).thenThrow(lost);
        assertSame(lost, assertThrows(AgentExecutionLostException.class,
                () -> answer(PROMPT, QaContextRequirement.RECENT_WORKOUTS, context(11, "run-lost"))));
        assertEquals(1, model.prompts.size());
    }

    @Test
    void toolBusinessFailurePreservesCodeAndStopsBeforeSecondModelCall() {
        var expected = new BusinessException("VALIDATION_ERROR", "参数错误", HttpStatus.BAD_REQUEST);
        when(executor.query(any(), any(), any(), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class))).thenThrow(expected);
        assertSame(expected, assertThrows(BusinessException.class,
                () -> answer(PROMPT, QaContextRequirement.RECENT_WORKOUTS, context(11, "run-invalid"))));
        assertEquals(1, model.prompts.size());
    }

    @Test
    void toolFailureGetsSafeMessageInsteadOfDatabaseDetails() {
        when(executor.query(any(), any(), any(), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class))).thenThrow(new IllegalStateException("private-db-detail"));
        var error = assertThrows(BusinessException.class,
                () -> answer(PROMPT, QaContextRequirement.RECENT_WORKOUTS, context(11, "run-failed")));
        assertEquals("AGENT_TOOL_EXECUTION_FAILED", error.getCode());
        assertFalse(error.getMessage().contains("private-db-detail"));
        assertEquals(1, model.prompts.size());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void missingRequestPartsFailBeforeModelOrExecutor(int kind) {
        assertThrows(BusinessException.class, () -> answer(kind == 0 ? null : PROMPT,
                kind == 1 ? null : QaContextRequirement.RECENT_WORKOUTS,
                kind == 2 ? null : context(11, "run-missing")));
        assertTrue(model.prompts.isEmpty());
        verifyNoInteractions(plain, executor);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void mixedQueriesCanCallBothToolsInEitherOrderAndReceiveBothResults(boolean profileFirst) {
        var context = context(11, "run-both");
        List<String> names = profileFirst ? List.of(FitnessProfileTools.TOOL_NAME, RecentWorkoutTools.TOOL_NAME)
                : List.of(RecentWorkoutTools.TOOL_NAME, FitnessProfileTools.TOOL_NAME);
        model.handler = p -> {
            int count = responses(p).size();
            if (count == 2) return Flux.just(text("根据目标和训练记录生成综合回答"));
            String name = names.get(count);
            return Flux.just(tools(name, name.equals(FitnessProfileTools.TOOL_NAME) ? "{}" : ARGUMENTS, 1));
        };
        assertEquals("根据目标和训练记录生成综合回答", answer(PROMPT, QaContextRequirement.USER_DATA_AND_RECENT_WORKOUTS, context));
        verify(profiles).query(same(context), any());
        verify(executor).query(same(context), eq(7), eq(5), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class));
        var responses = responses(model.prompts.getLast());
        assertEquals(names, responses.stream().map(ToolResponseMessage.ToolResponse::name).toList());
        var profile = responses.stream().filter(r -> r.name().equals(FitnessProfileTools.TOOL_NAME)).findFirst().orElseThrow();
        assertEquals(4, json.readTree(profile.responseData()).path("weeklyTrainingDays").intValue());
        assertEquals("68.25", json.readTree(profile.responseData()).path("weightKg").asString());
        assertFalse(model.prompts.getFirst().getSystemMessage().getText().contains("68.25"));
        verifyNoInteractions(plain);
    }

    @Test
    void twoDifferentToolsInOneModelBatchUseSameTrustedContext() {
        model.handler = p -> Flux.just(responses(p).isEmpty() ? new org.springframework.ai.chat.model.ChatResponse(List.of(
                new org.springframework.ai.chat.model.Generation(AssistantMessage.builder().content("").toolCalls(List.of(
                        new AssistantMessage.ToolCall("profile-batch", "function", FitnessProfileTools.TOOL_NAME, "{}"),
                        new AssistantMessage.ToolCall("workout-batch", "function", RecentWorkoutTools.TOOL_NAME, ARGUMENTS))).build())))
                : text("批量查询完成"));
        var context = context(11, "batch");
        assertEquals("批量查询完成", answer(PROMPT, QaContextRequirement.USER_DATA_AND_RECENT_WORKOUTS, context));
        verify(profiles).query(same(context), any());
        verify(executor).query(same(context), eq(7), eq(5), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class));
        assertEquals(2, responses(model.prompts.getLast()).size());
    }

    @ParameterizedTest
    @EnumSource(value = QaContextRequirement.class, names = {"USER_DATA", "RECENT_WORKOUTS"})
    void modelCannotInvokeToolOutsidePerRequestWhitelist(QaContextRequirement requirement) {
        String forbidden = requirement == QaContextRequirement.USER_DATA ? RecentWorkoutTools.TOOL_NAME : FitnessProfileTools.TOOL_NAME;
        model.handler = p -> Flux.just(tools(forbidden, "{}", 1));
        assertThrows(BusinessException.class, () -> answer(PROMPT, requirement, context(11, "forbidden")));
        verifyNoInteractions(executor, profiles);
        assertEquals(1, model.prompts.size());
    }

    @Test
    void combinedBudgetCountsBothKindsAndStopsThirdCall() {
        model.handler = p -> {
            String name = responses(p).isEmpty() ? FitnessProfileTools.TOOL_NAME : RecentWorkoutTools.TOOL_NAME;
            return Flux.just(tools(name, name.equals(FitnessProfileTools.TOOL_NAME) ? "{}" : ARGUMENTS, 1));
        };
        var error = assertThrows(BusinessException.class,
                () -> answer(PROMPT, QaContextRequirement.USER_DATA_AND_RECENT_WORKOUTS, context(11, "combined-limit")));
        assertEquals("AGENT_TOOL_LIMIT_EXCEEDED", error.getCode());
        assertEquals("本轮数据查询次数已达上限，请简化问题后重试", error.getMessage());
        verify(profiles).query(any(), any());
        verify(executor).query(any(), any(), any(), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class));
        assertEquals(3, model.prompts.size());
    }

    @Test
    void profileQueryFailureIsSafeAndStopsBeforeModelContinuation() {
        when(profiles.query(any(), any())).thenThrow(new IllegalStateException("private-profile-db-detail"));
        model.handler = p -> Flux.just(tools(FitnessProfileTools.TOOL_NAME, "{}", 1));
        var error = assertThrows(BusinessException.class,
                () -> answer(PROMPT, QaContextRequirement.USER_DATA, context(11, "profile-failed")));
        assertEquals("AGENT_TOOL_EXECUTION_FAILED", error.getCode());
        assertEquals("读取个人数据失败，请稍后重试", error.getMessage());
        assertEquals(1, model.prompts.size()); verifyNoInteractions(executor);
    }

    @Test
    void profileLeaseLossIsNotConvertedToSafeToolText() {
        var lost = new AgentExecutionLostException("profile-lost");
        when(profiles.query(any(), any())).thenThrow(lost);
        model.handler = p -> Flux.just(tools(FitnessProfileTools.TOOL_NAME, "{}", 1));
        assertSame(lost, assertThrows(AgentExecutionLostException.class,
                () -> answer(PROMPT, QaContextRequirement.USER_DATA, context(11, "profile-lost"))));
        assertEquals(1, model.prompts.size());
    }

    private String answer(AgentPrompt prompt, QaContextRequirement requirement, AgentToolExecutionContext context) {
        return gateway.stream(prompt, requirement, context).map(AgentModelChunk::content)
                .collectList().map(values -> String.join("", values)).block(WAIT);
    }

    private static RecentWorkoutQueryService.Result result(long total, boolean truncated) {
        var items = total == 0 ? List.<RecentWorkoutQueryService.Item>of() : List.of(
                new RecentWorkoutQueryService.Item(81L, OffsetDateTime.parse("2026-11-21T01:00:00Z"), 30L, new BigDecimal("1000")));
        return new RecentWorkoutQueryService.Result(LocalDate.of(2026,11,15), LocalDate.of(2026,11,21),
                "UTC", "COMPLETED", total, items.size(), truncated, items);
    }

    private static AgentToolExecutionContext context(long userId, String runId) {
        var run = new AgentRun(); run.setId(runId); run.setUserId(userId); run.setCreatedAt(LocalDateTime.of(2026,11,21,0,5));
        return AgentToolExecutionContext.from(new AgentTaskExecution(run,
                new AgentExecutionLease(userId, runId, "local-token-" + runId), null));
    }
}
