package com.jaxon.smart_gym.agent.internal.service;

import static com.jaxon.smart_gym.agent.internal.prompt.IntentPromptTestVersions.V1;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;
import com.jaxon.smart_gym.agent.internal.context.HealthCoachContextLoader;
import com.jaxon.smart_gym.agent.internal.domain.*;
import com.jaxon.smart_gym.agent.internal.dto.*;
import com.jaxon.smart_gym.agent.internal.entity.AgentRun;
import com.jaxon.smart_gym.agent.internal.gateway.AgentQaModelGateway;
import com.jaxon.smart_gym.agent.internal.model.*;
import com.jaxon.smart_gym.agent.internal.prompt.AgentPromptBuilder;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.identity.internal.service.RefreshTokenService;

import reactor.core.publisher.Flux;

/** 真实编排和问答提示词；外部模型、健康资料及事务边界用替身观测调用。 */
class AgentOnDemandContextOrchestratorTests {
    private static final long USER = 75001L;
    private static final String RUN = "run_on_demand", TOKEN = "test-lease-token";
    private static final LocalDate DATE = LocalDate.of(2026, 11, 21);
    private static final List<AgentChatMessage> HISTORY = List.of(
            new AgentChatMessage(AgentMessageRole.USER, "我想学习营养知识"),
            new AgentChatMessage(AgentMessageRole.ASSISTANT, "可以从蛋白质开始"));
    private static final AgentHistoryWindow HISTORY_WINDOW = new AgentHistoryWindow(HISTORY, 5, false, false, false);
    private final AgentRunTransactionService transactions = mock(AgentRunTransactionService.class);
    private final AgentQaModelGateway gateway = mock(AgentQaModelGateway.class);
    private final HealthCoachContextLoader loader = mock(HealthCoachContextLoader.class);
    private final AgentConversationHistoryLoader history = mock(AgentConversationHistoryLoader.class);
    private final AgentIntentClassifier classifier = mock(AgentIntentClassifier.class);
    private final WorkoutPlanRequirementsResolver resolver = mock(WorkoutPlanRequirementsResolver.class);
    private final WorkoutExerciseCandidateLoader candidates = mock(WorkoutExerciseCandidateLoader.class);
    private final WorkoutPlanDraftGenerator drafts = mock(WorkoutPlanDraftGenerator.class);
    private final WorkoutPlanDraftValidator validator = mock(WorkoutPlanDraftValidator.class);
    private final WorkoutTaskStateStore taskStates = mock(WorkoutTaskStateStore.class);
    private final MealRecordPreviewService mealPreview = mock(MealRecordPreviewService.class);
    private final AgentTaskRunner runner = mock(AgentTaskRunner.class);
    private final ExercisePreferencePreviewService exercisePreferencePreviews = mock(ExercisePreferencePreviewService.class);
    private final AgentRunOrchestrator orchestrator = new AgentRunOrchestrator(mock(RefreshTokenService.class),
            transactions, new AgentPromptBuilder(), gateway, loader, history, classifier, resolver, candidates, drafts, validator, runner, taskStates, mealPreview, mock(AgentMealPlanDraftService.class), mock(KnowledgeRetriever.class), mock(WorkoutAdjustmentService.class), exercisePreferencePreviews, mock(WorkoutPlanRevisionService.class), mock(WorkoutRevisionResolver.class));
    private final List<Event> events = new ArrayList<>();
    private final AgentRunEventSink sink = (name, data) -> events.add(new Event(name, data));

    @BeforeEach
    void setUp() {
        when(transactions.pinIntentPrompt(anyLong(), anyString(), anyString())).thenReturn(V1);
        when(taskStates.load(anyLong(), anyString(), anyString(), anyString())).thenAnswer(call ->
                new WorkoutTaskState.Context(call.getArgument(0), call.getArgument(1), call.getArgument(2),
                        call.getArgument(3), 10, 0, null));
        when(history.loadWindow(anyLong(), anyString(), anyString(), anyString())).thenReturn(HISTORY_WINDOW);
        when(gateway.stream(any(), any(), nullable(AgentToolExecutionContext.class), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class))).thenReturn(Flux.just(new AgentModelChunk("测试回答"), new AgentModelChunk("\n第二段")));
        when(transactions.complete(anyLong(), anyString(), anyString(), anyString(), nullable(WorkoutTaskState.Update.class))).thenAnswer(call ->
                new AgentRunExecutionResponse(call.getArgument(1), "conv_test", "msg_answer",
                        AgentRunStatus.COMPLETED, call.getArgument(2), null));
    }

    @Test
    void rejectsHistoryLoadFailureBeforeClassificationAndFailsAtLoadContext() {
        var failure = new BusinessException("RESOURCE_NOT_FOUND", "请求消息不存在", HttpStatus.NOT_FOUND);
        when(history.loadWindow(USER, "conv_test", RUN, "msg_request")).thenThrow(failure);
        var actual = assertThrows(BusinessException.class, () -> run(request("当前问题", null)));
        assertEquals(failure.getCode(), actual.getCode());
        assertEquals(failure.getStatus(), actual.getStatus());
        assertEquals(failure.getMessage(), actual.getMessage());
        assertSame(failure, actual.getCause());
        verifyNoInteractions(classifier, gateway, loader, resolver, candidates, drafts, validator);
        verify(transactions).fail(eq(USER), eq(RUN), eq("LOAD_CONTEXT"), eq("RESOURCE_NOT_FOUND"),
                eq("请求消息不存在"), anyInt(), eq(TOKEN));
        verify(transactions, never()).contextLoaded(anyLong(), anyString(), any(), anyInt(), anyString());
        verify(transactions, never()).complete(anyLong(), anyString(), anyString(), anyString(), nullable(WorkoutTaskState.Update.class));
    }

    @Test
    void genericQaNeverReadsHealthDataEvenWhenTheLoaderWouldFail() {
        decision(QaContextRequirement.NONE);
        when(loader.load(anyLong(), any(), anyString())).thenThrow(new IllegalStateException("健康资料不可用"));
        var request = request("一个鸡蛋多少热量？", new SendMessageRequest.MessageContext(DATE.toString(), "Asia/Shanghai"));
        var result = run(request);
        assertEquals(AgentRunStatus.COMPLETED, result.status());
        assertEquals("测试回答\n第二段", result.content());
        verifyNoInteractions(loader, resolver, candidates, drafts, validator, runner);
        verify(taskStates).load(USER, "conv_test", RUN, "msg_request");
        var prompt = answerPrompt();
        assertNull(prompt.context());
        assertEquals(HISTORY, prompt.history());
        assertEquals(request.content(), prompt.userMessage());
        assertFalse(prompt.systemPrompt().contains("本轮已读取的用户健康资料："));
        assertEquals(List.of("load_context", "intent_detection", "generate_answer", "save_assistant_message"), statuses());
        assertEquals(List.of("测试回答", "\n第二段"), events.stream().filter(event -> event.data() instanceof AgentRunEventSink.Token)
                .map(event -> ((AgentRunEventSink.Token) event.data()).content()).toList());
        verify(transactions, never()).nodeSucceeded(anyLong(), anyString(), eq("LOAD_HEALTH_CONTEXT"), any(), anyInt(), anyString());
        var order = inOrder(history, classifier, transactions, gateway);
        order.verify(history).loadWindow(USER, "conv_test", RUN, "msg_request");
        order.verify(transactions).contextLoaded(eq(USER), eq(RUN), same(HISTORY_WINDOW), anyInt(), eq(TOKEN));
        order.verify(transactions).pinIntentPrompt(USER, RUN, TOKEN);
        order.verify(classifier).classify(request.content(), HISTORY, null, V1);
        order.verify(transactions).intentDetected(eq(USER), eq(RUN), any(), anyInt(), eq(TOKEN));
        order.verify(gateway).stream(any(), any(), nullable(AgentToolExecutionContext.class), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class));
        order.verify(transactions).replyPrepared(eq(USER), eq(RUN), eq("GENERATE_ANSWER"), eq(request.content()), eq(result.content()), anyInt(), eq(TOKEN));
        order.verify(transactions).complete(USER, RUN, result.content(), TOKEN, null);
        verifyNoMoreInteractions(gateway);
    }

    @Test
    void personalQaPassesTrustedToolContextAfterIntentPersistenceWithoutPreloadingProfile() {
        decision(QaContextRequirement.USER_DATA);
        when(loader.load(anyLong(), any(), anyString())).thenThrow(new AssertionError("QA must not preload"));
        var request = request("按我保存的档案给点建议", new SendMessageRequest.MessageContext(DATE.toString(), "Asia/Shanghai"));
        assertEquals(AgentRunStatus.COMPLETED, run(request).status());
        var order = inOrder(history, classifier, transactions, gateway);
        order.verify(history).loadWindow(USER, "conv_test", RUN, "msg_request");
        order.verify(transactions).contextLoaded(eq(USER), eq(RUN), same(HISTORY_WINDOW), anyInt(), eq(TOKEN));
        order.verify(transactions).pinIntentPrompt(USER, RUN, TOKEN);
        order.verify(classifier).classify(request.content(), HISTORY, null, V1);
        order.verify(transactions).intentDetected(eq(USER), eq(RUN), any(), anyInt(), eq(TOKEN));
        var context = ArgumentCaptor.forClass(AgentToolExecutionContext.class);
        order.verify(gateway).stream(any(), eq(QaContextRequirement.USER_DATA), context.capture(), same(sink));
        assertEquals(USER, context.getValue().userId());
        assertEquals(DATE, context.getValue().referenceDateUtc());
        assertNull(answerPrompt().context());
        assertEquals(HISTORY, answerPrompt().history());
        verifyNoInteractions(loader);
        assertFalse(statuses().contains("load_health_context"));
    }

    @Test
    void matchedExercisePreferenceIsPassedToDraftTransaction() {
        when(classifier.classify(anyString(), anyList(), nullable(WorkoutTaskState.class), eq(V1)))
                .thenReturn(new AgentIntentDecision(AgentIntent.AVOID_EXERCISE, false, null, null, "杠铃深蹲"));
        when(exercisePreferencePreviews.prepare("杠铃深蹲"))
                .thenReturn(new ExercisePreferencePreviewService.Resolved(42L, "杠铃深蹲"));

        var draft = new ExercisePreferenceDraft(42L, "杠铃深蹲");
        var expected = new AgentRunExecutionResponse(RUN, "conv_test", "msg_draft",
                AgentRunStatus.WAITING_CONFIRMATION, "长期避开动作草稿", null);
        when(transactions.exercisePreferenceDraftPrepared(USER, RUN, draft, TOKEN)).thenReturn(expected);

        var result = run(request("以后别给我安排杠铃深蹲", null));

        assertSame(expected, result);
        verify(exercisePreferencePreviews).prepare("杠铃深蹲");
        verify(transactions).exercisePreferenceDraftPrepared(USER, RUN, draft, TOKEN);
        verifyNoInteractions(loader, gateway, resolver);
    }

    @Test
    void workoutClarificationStillUsesHealthContextBeforeRequirementResolution() {
        when(classifier.classify(anyString(), anyList(), nullable(WorkoutTaskState.class), eq(V1))).thenReturn(new AgentIntentDecision(AgentIntent.WORKOUT_PLAN, false, null, null));
        var health = health(USER);
        when(loader.load(eq(USER), any(), anyString())).thenReturn(health);
        when(resolver.resolveTask(anyString(), anyList(), any(), any())).thenAnswer(call ->
                WorkoutTaskTestFixtures.turn(call.getArgument(3), WorkoutRequirementResolution.clarify(List.of("weeklyTrainingDays"), "每周可以训练几天？", List.of())));
        var result = run(request("安排今天的腿部训练，这次不做深蹲", null));
        assertEquals("每周可以训练几天？", result.content());
        verifyNoInteractions(exercisePreferencePreviews);
        var order = inOrder(loader, transactions, resolver);
        order.verify(loader).load(eq(USER), any(), eq("UTC"));
        order.verify(transactions).nodeSucceeded(eq(USER), eq(RUN), eq("LOAD_HEALTH_CONTEXT"), eq(Map.of("loaded", true)), anyInt(), eq(TOKEN));
        order.verify(resolver).resolveTask("安排今天的腿部训练，这次不做深蹲", HISTORY, health, new WorkoutTaskState.Context(USER, "conv_test", RUN, "msg_request", 10, 0, null));
        verifyNoInteractions(gateway, candidates, drafts, validator);
    }

    @Test
    void taskClarificationDoesNotLoadDataOrCallAnswerModel() {
        when(classifier.classify(anyString(), anyList(), nullable(WorkoutTaskState.class), eq(V1))).thenReturn(new AgentIntentDecision(null, true, "你希望修改什么？", null));
        var result = run(request("改一下", null));
        assertEquals("你希望修改什么？", result.content());
        verifyNoInteractions(loader, gateway, resolver);
        assertFalse(statuses().contains("load_health_context"));
        verify(transactions).replyPrepared(eq(USER), eq(RUN), eq("PREPARE_CLARIFICATION"), eq("改一下"), eq(result.content()), anyInt(), eq(TOKEN));
    }

    @Test
    void taskStateReadFailureStopsBeforeClassificationAndRecordsItsOwnNode() {
        var failure = new BusinessException("AGENT_WORKOUT_TASK_STATE_INVALID", "任务状态无效", HttpStatus.CONFLICT);
        when(taskStates.load(USER, "conv_test", RUN, "msg_request")).thenThrow(failure);
        var actual = assertThrows(BusinessException.class, () -> run(request("继续刚才的计划", null)));
        assertEquals(failure.getCode(), actual.getCode());
        verify(transactions).fail(eq(USER), eq(RUN), eq("LOAD_WORKOUT_TASK_STATE"), eq(failure.getCode()),
                eq(failure.getMessage()), anyInt(), eq(TOKEN));
        verifyNoInteractions(classifier, loader, resolver, candidates, drafts, gateway);
        assertTrue(events.stream().noneMatch(event -> event.name().equals("token")));
    }

    @Test
    void forwardsTrustedTaskContextAndPreparedUpdateThroughClarificationCommit() {
        var previous = WorkoutTaskTestFixtures.state(WorkoutTaskTestFixtures.fullPatch());
        var context = new WorkoutTaskState.Context(USER, "conv_test", RUN, "msg_request", 10, 1, previous);
        when(taskStates.load(USER, "conv_test", RUN, "msg_request")).thenReturn(context);
        when(classifier.classify(anyString(), anyList(), same(previous), eq(V1))).thenReturn(
                new AgentIntentDecision(AgentIntent.WORKOUT_PLAN, false, null, null));
        var health = health(USER);
        when(loader.load(eq(USER), any(), anyString())).thenReturn(health);
        var turn = WorkoutTaskTestFixtures.turn(context, WorkoutRequirementResolution.clarify(
                List.of("trainingDaysPerWeek"), "每周训练几天？", List.of()));
        when(resolver.resolveTask(anyString(), anyList(), same(health), same(context))).thenReturn(turn);
        var result = run(request("每周三四天吧", null));
        verify(classifier).classify("每周三四天吧", HISTORY, previous, V1);
        verify(resolver).resolveTask("每周三四天吧", HISTORY, health, context);
        verify(transactions).complete(eq(USER), eq(RUN), eq(result.content()), eq(TOKEN), same(turn.update()));
        verifyNoInteractions(candidates, drafts, gateway);
        assertEquals(1, events.stream().filter(event -> event.name().equals("token")).count());
    }

    @Test
    void sharedOrchestratorDoesNotCarryContextAcrossRunsOrUsers() {
        when(classifier.classify(anyString(), anyList(), nullable(WorkoutTaskState.class), eq(V1))).thenReturn(
                new AgentIntentDecision(AgentIntent.FITNESS_QA, false, null, QaContextRequirement.NONE),
                new AgentIntentDecision(AgentIntent.FITNESS_QA, false, null, QaContextRequirement.USER_DATA),
                new AgentIntentDecision(AgentIntent.FITNESS_QA, false, null, QaContextRequirement.NONE));
        var health = health(USER);
        when(loader.load(eq(USER), any(), eq("UTC"))).thenReturn(health);
        run(request("普通问题一", null));
        orchestrator.executeStarted(execution(USER, "run_personal", request("个人问题", null)), sink);
        orchestrator.executeStarted(execution(USER + 1, "run_other", request("普通问题二", null)), sink);
        var prompts = ArgumentCaptor.forClass(AgentPrompt.class);
        verify(gateway, times(3)).stream(prompts.capture(), any(), nullable(AgentToolExecutionContext.class), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class));
        assertNull(prompts.getAllValues().get(0).context());
        assertNull(prompts.getAllValues().get(1).context());
        assertNull(prompts.getAllValues().get(2).context());
        assertFalse(prompts.getAllValues().get(2).systemPrompt().contains("68.5"));
        verifyNoInteractions(loader);
    }

    static Stream<Arguments> invalidMetadata() {
        return Stream.of(
                Arguments.of("2026-02-30", "Asia/Shanghai", "VALIDATION_ERROR"),
                Arguments.of("21-11-2026", "UTC", "VALIDATION_ERROR"),
                Arguments.of("2026-11-21T10:00:00", "UTC", "VALIDATION_ERROR"),
                Arguments.of("tomorrow", "UTC", "VALIDATION_ERROR"),
                Arguments.of("2026-11-21", "Mars/Olympus", "INVALID_TIMEZONE"),
                Arguments.of("2026-11-21", "Asia/NoSuchCity", "INVALID_TIMEZONE"),
                Arguments.of("2026-11-21", "+25:00", "INVALID_TIMEZONE"),
                Arguments.of("2026-11-21", " Asia/Shanghai ", "INVALID_TIMEZONE"));
    }

    @ParameterizedTest
    @MethodSource("invalidMetadata")
    void invalidMetadataFailsBeforeHistoryClassificationAndHealthRead(String date, String zone, String code) {
        var error = assertThrows(BusinessException.class,
                () -> run(request("一个鸡蛋多少热量？", new SendMessageRequest.MessageContext(date, zone))));
        assertEquals(code, error.getCode());
        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, error.getStatus());
        verifyNoInteractions(history, classifier, loader, gateway);
        verify(transactions).fail(eq(USER), eq(RUN), eq("LOAD_CONTEXT"), eq(code), anyString(), anyInt(), eq(TOKEN));
        verify(transactions, never()).complete(anyLong(), anyString(), anyString(), anyString(), nullable(WorkoutTaskState.Update.class));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void missingDateAndTimezoneStillDefaultWithoutDependingOnLoaderValidation(int kind) {
        workoutDecision();
        when(loader.load(anyLong(), any(), anyString())).thenReturn(health(USER));
        var metadata = switch (kind) {
            case 0 -> (SendMessageRequest.MessageContext) null;
            case 1 -> new SendMessageRequest.MessageContext(null, null);
            default -> new SendMessageRequest.MessageContext(" \n", " \n");
        };
        var before = LocalDate.now(ZoneOffset.UTC);
        run(request("个人问题", metadata));
        var after = LocalDate.now(ZoneOffset.UTC);
        var date = ArgumentCaptor.forClass(LocalDate.class);
        verify(loader).load(eq(USER), date.capture(), eq("UTC"));
        assertTrue(date.getValue().equals(before) || date.getValue().equals(after));
    }

    @ParameterizedTest
    @ValueSource(strings = {"America/New_York", "+08:00"})
    void validTimezoneAndExplicitDateReachHealthLoader(String zone) {
        workoutDecision();
        when(loader.load(USER, DATE, zone)).thenReturn(health(USER));
        run(request("个人问题", new SendMessageRequest.MessageContext(DATE.toString(), zone)));
        verify(loader).load(USER, DATE, zone);
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "exception", "business"})
    void requiredHealthLoadFailureIsRecordedAtItsOwnStageAndNeverAnswers(String mode) {
        workoutDecision();
        if (mode.equals("exception")) when(loader.load(anyLong(), any(), anyString())).thenThrow(new IllegalStateException("测试读取失败"));
        if (mode.equals("business")) when(loader.load(anyLong(), any(), anyString())).thenThrow(
                new BusinessException("PROFILE_UNAVAILABLE", "档案暂不可用", HttpStatus.SERVICE_UNAVAILABLE));
        var error = assertThrows(BusinessException.class, () -> run(request("个人问题", null)));
        String code = mode.equals("business") ? "PROFILE_UNAVAILABLE" : "AGENT_EXECUTION_FAILED";
        assertEquals(code, error.getCode());
        verify(transactions).fail(eq(USER), eq(RUN), eq("LOAD_HEALTH_CONTEXT"), eq(code), anyString(), anyInt(), eq(TOKEN));
        verify(transactions, never()).nodeSucceeded(anyLong(), anyString(), eq("LOAD_HEALTH_CONTEXT"), any(), anyInt(), anyString());
        verify(transactions, never()).replyPrepared(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt(), anyString());
        verify(transactions, never()).complete(anyLong(), anyString(), anyString(), anyString(), nullable(WorkoutTaskState.Update.class));
        verifyNoInteractions(gateway, resolver, candidates, drafts);
        assertTrue(events.stream().noneMatch(event -> event.name().equals("token")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"history", "taskState", "intent", "health"})
    void losingLeaseAtAnyStageStopsWithoutPersistingAFailureOrAnswer(String stage) {
        workoutDecision();
        when(loader.load(anyLong(), any(), anyString())).thenReturn(health(USER));
        var lost = new AgentExecutionLostException(RUN);
        switch (stage) {
            case "history" -> doThrow(lost).when(transactions).contextLoaded(anyLong(), anyString(), any(AgentHistoryWindow.class), anyInt(), anyString());
            case "taskState" -> doThrow(lost).when(transactions).nodeSucceeded(anyLong(), anyString(), eq("LOAD_WORKOUT_TASK_STATE"), any(), anyInt(), anyString());
            case "intent" -> doThrow(lost).when(transactions).intentDetected(anyLong(), anyString(), any(), anyInt(), anyString());
            case "health" -> doThrow(lost).when(transactions).nodeSucceeded(anyLong(), anyString(), eq("LOAD_HEALTH_CONTEXT"), any(), anyInt(), anyString());
            default -> throw new AssertionError(stage);
        }
        assertSame(lost, assertThrows(AgentExecutionLostException.class, () -> run(request("个人问题", null))));
        verify(transactions, never()).fail(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt(), anyString());
        verify(transactions, never()).complete(anyLong(), anyString(), anyString(), anyString(), nullable(WorkoutTaskState.Update.class));
        verifyNoInteractions(gateway, resolver);
        if (!stage.equals("health")) verifyNoInteractions(loader);
    }

    @Test
    void answerFailureRemainsAnAnswerStageFailureAfterSkippingHealthData() {
        decision(QaContextRequirement.NONE);
        when(gateway.stream(any(), any(), nullable(AgentToolExecutionContext.class), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class))).thenReturn(Flux.empty());
        var error = assertThrows(BusinessException.class, () -> run(request("通用问题", null)));
        assertEquals("AGENT_OUTPUT_INVALID", error.getCode());
        verifyNoInteractions(loader);
        verify(transactions).fail(eq(USER), eq(RUN), eq("GENERATE_ANSWER"), eq("AGENT_OUTPUT_INVALID"), anyString(), anyInt(), eq(TOKEN));
    }

    @ParameterizedTest
    @EnumSource(QaContextRequirement.class)
    void fourModeRoutingPassesRequirementAndOnlyConstructsTrustedToolContextWhenNeeded(QaContextRequirement requirement) {
        decision(requirement);
        when(loader.load(anyLong(), any(), anyString())).thenReturn(health(USER));
        var result = run(request("数据路由验收", new SendMessageRequest.MessageContext("2099-01-01", "Asia/Shanghai")));
        assertEquals(AgentRunStatus.COMPLETED, result.status());
        var prompt = ArgumentCaptor.forClass(AgentPrompt.class);
        var toolContext = ArgumentCaptor.forClass(AgentToolExecutionContext.class);
        verify(gateway).stream(prompt.capture(), eq(requirement), toolContext.capture(), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class));
        verifyNoInteractions(loader, mealPreview);
        assertNull(prompt.getValue().context());
        assertFalse(statuses().contains("load_health_context"));
        if (requirement.allowsAnyTool()) {
            var context = toolContext.getValue();
            assertNotNull(context);
            assertEquals(USER, context.userId());
            assertEquals(RUN, context.runId());
            assertEquals(TOKEN, context.executionToken());
            assertEquals(DATE, context.referenceDateUtc(), "query date follows persisted Run, not request targetDate");
        } else {
            assertNull(toolContext.getValue());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"AGENT_TOOL_LIMIT_EXCEEDED", "AGENT_TOOL_EXECUTION_FAILED"})
    void toolFailuresUseExistingRunFailureAndNeverPersistAnAssistantAnswer(String code) {
        decision(QaContextRequirement.RECENT_WORKOUTS);
        var failure = new BusinessException(code, "安全失败提示", HttpStatus.BAD_GATEWAY);
        when(gateway.stream(any(), any(), any(), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class))).thenReturn(Flux.error(failure));
        var actual = assertThrows(BusinessException.class, () -> run(request("近期训练", null)));
        assertEquals(code, actual.getCode());
        assertEquals(failure.getStatus(), actual.getStatus());
        assertEquals(failure.getMessage(), actual.getMessage());
        verify(transactions).fail(eq(USER), eq(RUN), eq("GENERATE_ANSWER"), eq(code), eq("安全失败提示"), anyInt(), eq(TOKEN));
        verify(transactions, never()).complete(anyLong(), anyString(), anyString(), anyString(), nullable(WorkoutTaskState.Update.class));
        verifyNoInteractions(loader);
    }

    @Test
    void toolLeaseLossDoesNotAttemptToWriteFailureUsingAnInvalidToken() {
        decision(QaContextRequirement.RECENT_WORKOUTS);
        var lost = new AgentExecutionLostException(RUN);
        when(gateway.stream(any(), any(), any(), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class))).thenReturn(Flux.error(lost));
        assertSame(lost, assertThrows(AgentExecutionLostException.class, () -> run(request("近期训练", null))));
        verify(transactions, never()).fail(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt(), anyString());
        verify(transactions, never()).complete(anyLong(), anyString(), anyString(), anyString(), nullable(WorkoutTaskState.Update.class));
        verifyNoInteractions(loader);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void mealClarificationCompletesWithoutHealthLoadingWorkoutPublicationOrAnswerStreaming(boolean explicitDate) {
        when(classifier.classify(anyString(), anyList(), nullable(WorkoutTaskState.class), eq(V1))).thenReturn(
                new AgentIntentDecision(AgentIntent.MEAL_RECORD, false, null, null));
        var context = explicitDate ? new SendMessageRequest.MessageContext("2026-11-20", "Asia/Shanghai") : null;
        when(mealPreview.prepare(anyString(), any(), any(), any())).thenReturn(new MealRecordPreviewService.NeedsClarification("请补充具体份量"));
        when(transactions.complete(anyLong(), anyString(), anyString(), anyString(), nullable(WorkoutTaskState.Update.class)))
                .thenAnswer(call -> {
                    assertTrue(events.stream().noneMatch(event -> event.name().equals("token")), "提交完成前不能输出预览");
                    return new AgentRunExecutionResponse(RUN, "conv_test", "msg_answer", AgentRunStatus.COMPLETED, call.getArgument(2), null);
                });
        var result = run(request("早餐鸡蛋100克", context));
        assertEquals(AgentRunStatus.COMPLETED, result.status());
        verify(mealPreview).prepare("早餐鸡蛋100克", explicitDate ? DATE.minusDays(1) : DATE,
                java.time.ZoneId.of(explicitDate ? "Asia/Shanghai" : "UTC"), DATE.atTime(0, 5).toInstant(ZoneOffset.UTC));
        verify(transactions).replyPrepared(eq(USER), eq(RUN), eq("PREPARE_MEAL_RECORD_PREVIEW"), eq("早餐鸡蛋100克"), eq(result.content()), anyInt(), eq(TOKEN));
        verify(transactions).complete(USER, RUN, result.content(), TOKEN, null);
        assertTrue(statuses().contains("prepare_meal_record_preview"));
        assertFalse(statuses().contains("load_health_context"));
        assertEquals(1, events.stream().filter(event -> event.name().equals("token")).count());
        verifyNoInteractions(loader, gateway, resolver, candidates, drafts, validator);
        verify(taskStates, never()).publish(anyLong(), anyString(), anyString(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"AGENT_MODEL_TIMEOUT", "AGENT_MODEL_QUOTA_EXCEEDED", "AGENT_OUTPUT_INVALID"})
    void mealModelFailuresUsePreviewNodeAndNeverPersistOrEmitPreview(String code) {
        when(classifier.classify(anyString(), anyList(), nullable(WorkoutTaskState.class), eq(V1))).thenReturn(
                new AgentIntentDecision(AgentIntent.MEAL_RECORD, false, null, null));
        var failure = new BusinessException(code, "安全提示", HttpStatus.BAD_GATEWAY);
        when(mealPreview.prepare(anyString(), any(), any(), any())).thenThrow(failure);
        var actual = assertThrows(BusinessException.class, () -> run(request("早餐鸡蛋100克", null)));
        assertEquals(code, actual.getCode());
        assertEquals(failure.getStatus(), actual.getStatus());
        assertEquals(failure.getMessage(), actual.getMessage());
        verify(transactions).fail(eq(USER), eq(RUN), eq("PREPARE_MEAL_RECORD_PREVIEW"), eq(code), eq("安全提示"), anyInt(), eq(TOKEN));
        verify(transactions, never()).complete(anyLong(), anyString(), anyString(), anyString(), nullable(WorkoutTaskState.Update.class));
        assertTrue(events.stream().noneMatch(event -> event.name().equals("token")));
        verifyNoInteractions(loader, gateway, resolver);
    }

    @Test
    void mealReplySaveFailureDoesNotEmitRolledBackPreview() {
        when(classifier.classify(anyString(), anyList(), nullable(WorkoutTaskState.class), eq(V1))).thenReturn(
                new AgentIntentDecision(AgentIntent.MEAL_RECORD, false, null, null));
        when(mealPreview.prepare(anyString(), any(), any(), any())).thenReturn(new MealRecordPreviewService.NeedsClarification("请补充具体份量"));
        when(transactions.complete(anyLong(), anyString(), anyString(), anyString(), nullable(WorkoutTaskState.Update.class)))
                .thenThrow(new BusinessException("TEST_SAVE_FAILURE", "模拟保存失败", HttpStatus.INTERNAL_SERVER_ERROR));
        assertThrows(BusinessException.class, () -> run(request("早餐鸡蛋100克", null)));
        assertTrue(events.stream().noneMatch(event -> event.name().equals("token")));
        verify(transactions).fail(eq(USER), eq(RUN), eq("SAVE_ASSISTANT_MESSAGE"), eq("TEST_SAVE_FAILURE"), anyString(), anyInt(), eq(TOKEN));
    }

    @Test
    void mealExecutionLeaseLossDoesNotWriteFailure() {
        when(classifier.classify(anyString(), anyList(), nullable(WorkoutTaskState.class), eq(V1))).thenReturn(
                new AgentIntentDecision(AgentIntent.MEAL_RECORD, false, null, null));
        when(mealPreview.prepare(anyString(), any(), any(), any())).thenThrow(new AgentExecutionLostException(RUN));
        assertThrows(AgentExecutionLostException.class, () -> run(request("早餐鸡蛋100克", null)));
        verify(transactions, never()).fail(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt(), anyString());
        assertTrue(events.stream().noneMatch(event -> event.name().equals("token")));
    }

    private void workoutDecision() {
        when(classifier.classify(anyString(), anyList(), nullable(WorkoutTaskState.class), eq(V1))).thenReturn(
                new AgentIntentDecision(AgentIntent.WORKOUT_PLAN, false, null, null));
        when(resolver.resolveTask(anyString(), anyList(), any(), any())).thenAnswer(call ->
                WorkoutTaskTestFixtures.turn(call.getArgument(3), WorkoutRequirementResolution.clarify(List.of("weeklyTrainingDays"), "每周训练几天？", List.of())));
    }
    private void decision(QaContextRequirement requirement) {
        when(classifier.classify(anyString(), anyList(), nullable(WorkoutTaskState.class), eq(V1))).thenReturn(new AgentIntentDecision(AgentIntent.FITNESS_QA, false, null, requirement));
    }
    private AgentRunExecutionResponse run(SendMessageRequest request) {
        return orchestrator.executeStarted(execution(USER, RUN, request), sink);
    }
    private AgentPrompt answerPrompt() {
        var prompt = ArgumentCaptor.forClass(AgentPrompt.class);
        verify(gateway).stream(prompt.capture(), any(), nullable(AgentToolExecutionContext.class), any(com.jaxon.smart_gym.agent.internal.service.AgentRunEventSink.class));
        return prompt.getValue();
    }
    private List<String> statuses() {
        return events.stream().filter(event -> event.data() instanceof AgentRunEventSink.Status)
                .map(event -> ((AgentRunEventSink.Status) event.data()).node()).toList();
    }
    private SendMessageRequest request(String content, SendMessageRequest.MessageContext context) {
        return new SendMessageRequest(content, "client-test", context);
    }
    private AgentTaskExecution execution(long userId, String runId, SendMessageRequest request) {
        var run = new AgentRun();
        run.setCreatedAt(DATE.atTime(0, 5));
        run.setId(runId); run.setUserId(userId); run.setConversationId("conv_test"); run.setRequestMessageId("msg_request");
        return new AgentTaskExecution(run, new AgentExecutionLease(userId, runId, TOKEN), request);
    }
    private HealthCoachContext health(long userId) {
        return new HealthCoachContext(userId, DATE, "Asia/Shanghai", "MALE", 30, new BigDecimal("175"),
                new BigDecimal("68.5"), "BEGINNER", 3, 45, List.of("提升力量"), List.of(), true,
                List.of(new HealthCoachContext.EquipmentSnapshot(2L, "哑铃", 2)), List.of(10L));
    }
    private record Event(String name, Object data) {}
}
