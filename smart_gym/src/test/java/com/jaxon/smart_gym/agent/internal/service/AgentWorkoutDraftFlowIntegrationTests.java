package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;
import com.jaxon.smart_gym.agent.internal.context.HealthCoachContextLoader;
import com.jaxon.smart_gym.agent.internal.domain.*;
import com.jaxon.smart_gym.agent.internal.model.AgentPrompt;
import com.jaxon.smart_gym.agent.internal.prompt.AgentIntentPromptBuilder;
import com.jaxon.smart_gym.agent.internal.dto.*;
import com.jaxon.smart_gym.agent.internal.entity.AgentRun;
import com.jaxon.smart_gym.agent.internal.gateway.AgentModelGateway;
import com.jaxon.smart_gym.agent.internal.gateway.AgentQaModelGateway;
import com.jaxon.smart_gym.agent.internal.mapper.AgentMessageMapper;
import com.jaxon.smart_gym.agent.internal.model.*;
import com.jaxon.smart_gym.agent.internal.model.WorkoutCandidateSelection.Status;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements.EquipmentScope;
import com.jaxon.smart_gym.agent.internal.prompt.AgentPromptBuilder;
import com.jaxon.smart_gym.agent.internal.prompt.WorkoutPlanPromptBuilder;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.identity.internal.service.RefreshTokenService;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest.WorkoutPlanDayRequest;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest.WorkoutPlanExerciseRequest;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import tools.jackson.databind.json.JsonMapper;

/** 真实事务、MyBatis、隔离 MySQL；合成上下文和模拟模型，不访问外部模型或开发库。 */
@Testcontainers(disabledWithoutDocker = true)
@SpringJUnitConfig(AgentWorkoutDraftFlowIntegrationTests.TestConfiguration.class)
class AgentWorkoutDraftFlowIntegrationTests {
    private static final long USER = 94001L;
    private static final LocalDate START = LocalDate.of(2026, 11, 16);
    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName("agent_draft_flow_test")
            // 临时容器不需要复制日志；允许测试用户创建故障注入触发器。
            .withCommand("--skip-log-bin");
    @Autowired AgentRunOrchestrator orchestrator;
    @Autowired AgentRunTransactionService transactions;
    @Autowired AgentTaskService tasks;
    @Autowired AgentTaskRunner runner;
    @Autowired AgentRunService runs;
    @Autowired AgentMessageService messages;
    @Autowired AgentModelGateway gateway;
    @Autowired HealthCoachContextLoader contextLoader;
    @Autowired AgentConversationHistoryLoader historyLoader;
    @Autowired AgentIntentClassifier classifier;
    @Autowired WorkoutPlanRequirementsResolver resolver;
    @Autowired WorkoutExerciseCandidateLoader candidateLoader;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    String conversation;
    SendMessageRequest request;

    @BeforeEach
    void setUp() {
        jdbc.execute("DROP TRIGGER IF EXISTS fail_assistant_insert");
        jdbc.execute("DROP TRIGGER IF EXISTS fail_waiting_update");
        reset(gateway, contextLoader, historyLoader, classifier, resolver, candidateLoader);
        conversation = "conv_flow_" + UUID.randomUUID();
        jdbc.update("INSERT INTO agent_conversation (id,user_id,title) VALUES (?,?,'草稿接线验收')", conversation, USER);
        request = new SendMessageRequest("请制定一周徒手增肌计划", UUID.randomUUID().toString(),
                new SendMessageRequest.MessageContext("2026-11-12", "Asia/Shanghai"));
        when(contextLoader.load(eq(USER), any(), any())).thenReturn(context());
        when(historyLoader.loadWindow(eq(USER), eq(conversation), anyString(), anyString())).thenReturn(AgentHistoryWindow.empty());
        when(classifier.classify(anyString(), anyList(), nullable(com.jaxon.smart_gym.agent.internal.model.WorkoutTaskState.class), any())).thenReturn(new AgentIntentDecision(AgentIntent.WORKOUT_PLAN, false, null, null));
        when(resolver.resolveTask(anyString(), anyList(), any(), any())).thenAnswer(call ->
                WorkoutTaskTestFixtures.turn(call.getArgument(3), WorkoutRequirementResolution.ready(requirements(), List.of("采用徒手训练"))));
        when(candidateLoader.load(any(), any())).thenReturn(new WorkoutCandidateSelection(Status.READY, candidates(), List.of(), null));
        when(gateway.generateStructured(any(), eq(WorkoutPlanDraft.class))).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive(), "模型调用不能持有数据库事务");
            return draft(10L, List.of("采用徒手训练", "每周三次"));
        });
    }

    @Test
    void classifierTimeoutKeepsTheVersionCommittedBeforeCallingTheModel() {
        useRealClassifier();
        String runId = transactions.start(USER, conversation, request).run().getId();
        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class))).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals("v1", promptVersion(runId));
            AgentPrompt prompt = call.getArgument(0);
            assertTrue(prompt.systemPrompt().startsWith("你是 SmartGym Copilot 的用户意图分类器。"));
            throw new BusinessException("MODEL_TIMEOUT", "模拟分类模型超时", HttpStatus.GATEWAY_TIMEOUT);
        });

        var error = assertThrows(BusinessException.class,
                () -> runner.run(runId, execution -> orchestrator.executeStarted(execution, AgentRunEventSink.NOOP)));
        assertEquals("MODEL_TIMEOUT", error.getCode());
        assertEquals(AgentRunStatus.FAILED, runs.getDetail(USER, runId).status());
        assertEquals("v1", promptVersion(runId));
        assertEquals(1, count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node='INTENT_DETECTION' AND status='FAILED'", runId));
    }

    @Test
    void switchingActiveVersionKeepsPinnedRunOnV1AndUsesV2ForNewRun() {
        useRealClassifier();
        jdbc.update("""
                INSERT INTO prompt_version (prompt_name, version, content_sha256)
                VALUES ('intent-classifier', 'v2', ?)
                """, "6de5a02998902a14dea2b60669e6f490c17b208dd93230b2a0aedd83cb9b4c7a");
        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class))).thenReturn(
                new AgentIntentDecision(AgentIntent.WORKOUT_PLAN, false, null, null));
        String oldRunId = transactions.start(USER, conversation, request).run().getId();
        try {
            var oldRun = runner.run(oldRunId, execution -> {
                assertEquals("v1", transactions.pinIntentPrompt(USER, oldRunId, execution.lease().token()).version());
                activatePrompt("v2");
                return orchestrator.executeStarted(execution, AgentRunEventSink.NOOP);
            });
            assertEquals(AgentRunStatus.WAITING_CONFIRMATION, oldRun.status());
            var newRequest = new SendMessageRequest(request.content(), UUID.randomUUID().toString(), request.context());
            var newRun = orchestrator.execute(USER, conversation, newRequest);
            assertEquals(AgentRunStatus.WAITING_CONFIRMATION, newRun.status());
            assertEquals("v1", promptVersion(oldRunId));
            assertEquals("v2", promptVersion(newRun.runId()));
            var prompts = org.mockito.ArgumentCaptor.forClass(AgentPrompt.class);
            verify(gateway, times(2)).generateStructured(prompts.capture(), eq(AgentIntentDecision.class));
            assertTrue(prompts.getAllValues().getFirst().systemPrompt().startsWith("你是 SmartGym Copilot 的用户意图分类器。"));
            assertTrue(prompts.getAllValues().getLast().systemPrompt().startsWith("验收用意图分类 v2。"));
        } finally {
            activatePrompt("v1");
        }
    }

    private void useRealClassifier() {
        var realClassifier = new AgentIntentClassifier(new AgentIntentPromptBuilder(JsonMapper.builder().build()), gateway);
        when(classifier.classify(anyString(), anyList(), nullable(WorkoutTaskState.class), any()))
                .thenAnswer(call -> realClassifier.classify(call.getArgument(0), call.getArgument(1),
                        call.getArgument(2), call.getArgument(3)));
    }

    private void activatePrompt(String version) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.update("UPDATE prompt_version SET enabled=0 WHERE prompt_name='intent-classifier' AND enabled=1");
            assertEquals(1, jdbc.update("UPDATE prompt_version SET enabled=1 WHERE prompt_name='intent-classifier' AND version=?", version));
        });
    }

    private String promptVersion(String runId) {
        return jdbc.queryForObject("""
                SELECT pv.version FROM agent_run ar JOIN prompt_version pv ON pv.id=ar.prompt_version_id WHERE ar.id=?
                """, String.class, runId);
    }

    @Test
    void exercisePreferenceDraftSurvivesReplayAndDoesNotWritePreference() {
        String exerciseName = "待确认验收动作_" + UUID.randomUUID();
        jdbc.update("INSERT INTO exercise (name) VALUES (?)", exerciseName);
        Long exerciseId = jdbc.queryForObject("SELECT id FROM exercise WHERE name = ?", Long.class, exerciseName);
        request = new SendMessageRequest("以后别安排" + exerciseName, UUID.randomUUID().toString(), null);
        when(classifier.classify(anyString(), anyList(), nullable(WorkoutTaskState.class), any()))
                .thenReturn(new AgentIntentDecision(AgentIntent.AVOID_EXERCISE, false, null, null, exerciseName));

        var started = transactions.start(USER, conversation, request);
        var previews = new ArrayList<AgentRunEventSink.PlanPreview>();
        new AgentTaskWorker(runner, orchestrator, runs).execute(USER, started.run().getId(), (eventName, event) -> {
            if ("plan_preview".equals(eventName)) {
                previews.add(assertInstanceOf(AgentRunEventSink.PlanPreview.class, event));
            }
        }, () -> {});

        var stored = runs.getDetail(USER, started.run().getId());
        assertEquals(AgentRunStatus.WAITING_CONFIRMATION, stored.status());
        assertEquals(AgentConfirmationStatus.PENDING, stored.confirmationStatus());
        assertEquals(AgentDraftType.EXERCISE_PREFERENCE, stored.draftType());
        assertNotNull(stored.draftExpiresAt());
        var draft = assertInstanceOf(Map.class, stored.draft().get("exercisePreference"));
        assertEquals(exerciseId.longValue(), assertInstanceOf(Number.class, draft.get("exerciseId")).longValue());
        assertEquals(exerciseName, draft.get("exerciseName"));
        assertEquals(1, previews.size());
        assertEquals(stored.draftType(), previews.getFirst().draftType());
        assertEquals(stored.draft(), previews.getFirst().draft());
        assertEquals(stored.draftExpiresAt(), previews.getFirst().expiresAt());
        assertTrue(previews.getFirst().requiresConfirmation());
        var replay = orchestrator.execute(USER, conversation, request);
        assertEquals(stored.runId(), replay.runId());
        assertEquals(stored.draft(), replay.detail().draft());
        assertEquals(0, count("SELECT COUNT(*) FROM user_avoided_exercise WHERE user_id=?", USER));
        assertEquals(1, count("SELECT COUNT(*) FROM agent_message WHERE run_id=? AND role='ASSISTANT'", stored.runId()));
        verifyNoInteractions(contextLoader, gateway);
    }

    @Test
    void commitsDraftPendingStateAssistantAndStepsTogether() {
        var result = execute();
        assertEquals(AgentRunStatus.WAITING_CONFIRMATION, result.status());
        var run = result.detail();
        assertEquals(AgentConfirmationStatus.PENDING, run.confirmationStatus());
        assertEquals(AgentDraftType.WORKOUT_PLAN, run.draftType());
        assertNotNull(run.draftExpiresAt());
        assertNull(run.completedAt());
        assertEquals(List.of("采用徒手训练", "每周三次"), run.draft().get("assumptions"));
        assertEquals(1, count("SELECT COUNT(*) FROM agent_message WHERE run_id=? AND role='ASSISTANT'", result.runId()));
        assertEquals(result.assistantMessageId(), jdbc.queryForObject(
                "SELECT id FROM agent_message WHERE run_id=? AND role='ASSISTANT'", String.class, result.runId()));
        assertEquals(5, count("""
                SELECT COUNT(*) FROM agent_step WHERE run_id=? AND status='SUCCESS'
                AND node IN ('RESOLVE_WORKOUT_REQUIREMENTS','LOAD_WORKOUT_CANDIDATES',
                'GENERATE_WORKOUT_DRAFT','FINALIZE_WORKOUT_DRAFT','SAVE_WORKOUT_DRAFT')
                """, result.runId()));
        assertEquals(0, count("SELECT COUNT(*) FROM workout_plan WHERE user_id=?", USER));
        verify(gateway, times(1)).generateStructured(any(), eq(WorkoutPlanDraft.class));
        assertFalse(messages.listMessages(USER, conversation, 1, 50).items().isEmpty());
    }

    @Test
    void incompleteRequirementsCompleteClarificationWithoutDraftModel() {
        doAnswer(call -> WorkoutTaskTestFixtures.turn(call.getArgument(3),
                WorkoutRequirementResolution.clarify(List.of("durationWeeks"), "你希望制定几周的计划？", List.of())))
                .when(resolver).resolveTask(anyString(), anyList(), any(), any());
        var result = execute();
        assertEquals(AgentRunStatus.COMPLETED, result.status());
        assertEquals("你希望制定几周的计划？", result.content());
        assertNull(result.detail().draft());
        verifyNoInteractions(candidateLoader, gateway);
    }

    @ParameterizedTest
    @EnumSource(value = Status.class, names = {"NEEDS_CLARIFICATION", "NO_CANDIDATES", "REQUIRES_REVIEW"})
    void unavailableCandidatesCompleteWithoutDraftModel(Status status) {
        when(candidateLoader.load(any(), any())).thenReturn(
                new WorkoutCandidateSelection(status, List.of(), List.of(), "候选不可用：" + status));
        var result = execute();
        assertEquals(AgentRunStatus.COMPLETED, result.status());
        assertEquals("候选不可用：" + status, result.content());
        assertEquals(AgentConfirmationStatus.NOT_REQUIRED, result.detail().confirmationStatus());
        assertNull(result.detail().draft());
        verifyNoInteractions(gateway);
    }

    @Test
    void inventedExercisePersistsFailureAtDraftGeneration() {
        when(gateway.generateStructured(any(), eq(WorkoutPlanDraft.class))).thenReturn(draft(999999L, List.of()));
        assertFailure("AGENT_OUTPUT_INVALID", "GENERATE_WORKOUT_DRAFT");
    }

    @Test
    void modelUnavailableRetainsModelCode() {
        when(gateway.generateStructured(any(), eq(WorkoutPlanDraft.class))).thenThrow(
                new BusinessException("MODEL_UNAVAILABLE", "测试模型不可用", HttpStatus.BAD_GATEWAY));
        assertFailure("MODEL_UNAVAILABLE", "GENERATE_WORKOUT_DRAFT");
    }

    @Test
    void tooManyMergedAssumptionsFailFinalValidationBeforeSaving() {
        when(gateway.generateStructured(any(), eq(WorkoutPlanDraft.class)))
                .thenReturn(draft(10L, IntStream.range(0, 10).mapToObj(i -> "模型假设" + i).toList()));
        assertFailure("AGENT_OUTPUT_INVALID", "FINALIZE_WORKOUT_DRAFT");
    }

    @Test
    void assistantInsertFailureRollsBackDraftAndPendingStateButRecordsFailure() {
        jdbc.execute("""
                CREATE TRIGGER fail_assistant_insert BEFORE INSERT ON agent_message FOR EACH ROW
                BEGIN IF NEW.role = 'ASSISTANT' THEN
                SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='acceptance assistant insert failure';
                END IF; END
                """);
        assertFailure("AGENT_EXECUTION_FAILED", "SAVE_WORKOUT_DRAFT");
    }

    @Test
    void transitionFailureRollsBackDraftAssistantAndSaveStepButRecordsFailure() {
        jdbc.execute("""
                CREATE TRIGGER fail_waiting_update BEFORE UPDATE ON agent_run FOR EACH ROW
                BEGIN IF NEW.status = 'WAITING_CONFIRMATION' THEN
                SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='acceptance waiting transition failure';
                END IF; END
                """);
        assertFailure("AGENT_EXECUTION_FAILED", "SAVE_WORKOUT_DRAFT");
    }

    @Test
    void sseResponsePublishesCommittedPreviewThenTextThenDone() throws Exception {
        var executor = mock(org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor.class);
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            return null;
        }).when(executor).execute(any(Runnable.class));
        var streamService = new AgentStreamService(transactions, new AgentTaskDispatcher(
                tasks, new AgentTaskWorker(runner, orchestrator, runs), executor));
        var controller = new com.jaxon.smart_gym.agent.internal.controller.AgentController(
                mock(AgentConversationService.class), messages, runs, streamService);
        var jwt = org.springframework.security.oauth2.jwt.Jwt.withTokenValue("synthetic-test-token")
                .header("alg", "none").subject(Long.toString(USER)).build();
        var principalResolver = new org.springframework.web.method.support.HandlerMethodArgumentResolver() {
            @Override
            public boolean supportsParameter(org.springframework.core.MethodParameter parameter) {
                return parameter.getParameterType() == org.springframework.security.oauth2.jwt.Jwt.class;
            }
            @Override
            public Object resolveArgument(org.springframework.core.MethodParameter parameter,
                    org.springframework.web.method.support.ModelAndViewContainer container,
                    org.springframework.web.context.request.NativeWebRequest request,
                    org.springframework.web.bind.support.WebDataBinderFactory factory) {
                return jwt;
            }
        };
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller)
                .setCustomArgumentResolvers(principalResolver).build();
        var mapper = JsonMapper.builder().build();
        var pending = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                        "/api/v1/agent/conversations/{conversationId}/messages", conversation)
                .contentType("application/json").accept("text/event-stream")
                .content(mapper.writeValueAsString(request)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.request().asyncStarted())
                .andReturn();
        var response = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch(pending))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andReturn().getResponse();
        assertTrue(response.getContentType().startsWith("text/event-stream"));
        String body = response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        int previewAt = body.indexOf("event:plan_preview");
        int tokenAt = body.indexOf("event:token");
        int doneAt = body.indexOf("event:done");
        assertTrue(previewAt >= 0 && tokenAt > previewAt && doneAt > tokenAt, body);
        assertFalse(body.contains("event:error"), body);
        var matcher = java.util.regex.Pattern.compile("event:done\\Rdata:(\\{[^\\r\\n]*\\})").matcher(body);
        assertTrue(matcher.find(), body);
        var done = mapper.readTree(matcher.group(1));
        String runId = done.get("runId").asText();
        assertEquals("WAITING_CONFIRMATION", done.get("status").asText());
        assertEquals(AgentRunStatus.WAITING_CONFIRMATION, runs.getDetail(USER, runId).status());
        assertEquals(done.get("messageId").asText(), jdbc.queryForObject(
                "SELECT id FROM agent_message WHERE run_id=? AND role='ASSISTANT'", String.class, runId));
    }

    @Test
    void sseDeliveryFailureAfterCommitDoesNotChangePendingDraft() throws IOException {
        var result = execute();
        SseEmitter emitter = mock(SseEmitter.class);
        doThrow(new IOException("模拟客户端断线")).when(emitter).send(any(SseEmitter.SseEventBuilder.class));
        var sink = new AgentStreamService.SseEventSink(emitter, result.runId());
        sink.send("plan_preview", result.detail().draft());
        sink.send("done", result);
        assertEquals(AgentRunStatus.WAITING_CONFIRMATION, runs.getDetail(USER, result.runId()).status());
        assertEquals(AgentConfirmationStatus.PENDING, runs.getDetail(USER, result.runId()).confirmationStatus());
        assertEquals(1, count("SELECT COUNT(*) FROM agent_message WHERE run_id=? AND role='ASSISTANT'", result.runId()));
        verify(emitter, times(1)).send(any(SseEmitter.SseEventBuilder.class));
    }

    @Test
    void anotherUserCannotReadSavedDraft() {
        var result = execute();
        var failure = assertThrows(BusinessException.class, () -> runs.getDetail(USER + 1, result.runId()));
        assertEquals(HttpStatus.NOT_FOUND, failure.getStatus());
    }

    @Test
    void duplicateRequestDoesNotGenerateDraftAgain() {
        var first = orchestrator.execute(USER, conversation, request);
        var second = orchestrator.execute(USER, conversation, request);
        assertEquals(first.runId(), second.runId());
        assertEquals(AgentRunStatus.WAITING_CONFIRMATION, second.status());
        assertEquals(first.assistantMessageId(), second.assistantMessageId());
        verify(gateway, times(1)).generateStructured(any(), eq(WorkoutPlanDraft.class));
        verify(classifier, times(1)).classify(anyString(), anyList(), nullable(com.jaxon.smart_gym.agent.internal.model.WorkoutTaskState.class), any());
        assertEquals(1, count("SELECT COUNT(*) FROM agent_run WHERE conversation_id=?", conversation));
        assertEquals(1, count("SELECT COUNT(*) FROM agent_message WHERE conversation_id=? AND role='USER'", conversation));
        assertEquals(1, count("SELECT COUNT(*) FROM agent_message WHERE run_id=? AND role='ASSISTANT'", first.runId()));
    }

    @Test
    void duplicateFailedRequestReturnsOriginalFailure() {
        when(gateway.generateStructured(any(), eq(WorkoutPlanDraft.class))).thenThrow(
                new BusinessException("MODEL_UNAVAILABLE", "模拟模型不可用", HttpStatus.SERVICE_UNAVAILABLE));
        assertThrows(BusinessException.class, () -> orchestrator.execute(USER, conversation, request));
        var replay = orchestrator.execute(USER, conversation, request);
        assertEquals(AgentRunStatus.FAILED, replay.status());
        assertEquals("MODEL_UNAVAILABLE", replay.detail().errorCode());
        assertNull(replay.assistantMessageId());
        verify(gateway, times(1)).generateStructured(any(), eq(WorkoutPlanDraft.class));
        verify(classifier, times(1)).classify(anyString(), anyList(), nullable(com.jaxon.smart_gym.agent.internal.model.WorkoutTaskState.class), any());
        assertEquals(1, count("SELECT COUNT(*) FROM agent_run WHERE conversation_id=?", conversation));
    }

    private AgentRunExecutionResponse execute() {
        return orchestrator.execute(USER, conversation, request);
    }
    private void assertFailure(String code, String node) {
        AgentRun run = transactions.start(USER, conversation, request).run();
        var failure = assertThrows(BusinessException.class,
                () -> runner.run(run.getId(), execution -> orchestrator.executeStarted(execution, AgentRunEventSink.NOOP)));
        assertEquals(code, failure.getCode());
        var detail = runs.getDetail(USER, run.getId());
        assertEquals(AgentRunStatus.FAILED, detail.status());
        assertEquals(code, detail.errorCode());
        assertNotNull(detail.completedAt());
        assertNull(detail.draft());
        assertNull(detail.draftType());
        assertNull(detail.draftExpiresAt());
        assertEquals(AgentConfirmationStatus.NOT_REQUIRED, detail.confirmationStatus());
        assertEquals(0, count("SELECT COUNT(*) FROM agent_message WHERE run_id=? AND role='ASSISTANT'", run.getId()));
        assertEquals(0, count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node='SAVE_WORKOUT_DRAFT' AND status='SUCCESS'", run.getId()));
        assertEquals(1, count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node=? AND status='FAILED'", run.getId(), node));
    }
    private int count(String sql, Object... args) { return jdbc.queryForObject(sql, Integer.class, args); }
    private static HealthCoachContext context() {
        return new HealthCoachContext(USER, START, "Asia/Shanghai", null, null, null, null,
                "BEGINNER", 3, 45, List.of("MUSCLE_GAIN"), List.of(), true, List.of(), List.of());
    }
    private static WorkoutPlanRequirements requirements() {
        return new WorkoutPlanRequirements("MUSCLE_GAIN", START, START.plusDays(6), 1, 3, 45,
                List.of(1, 3, 5), EquipmentScope.BODYWEIGHT_ONLY);
    }
    private static List<WorkoutExerciseCandidate> candidates() {
        return List.of(new WorkoutExerciseCandidate(10L, "测试俯卧撑", "BEGINNER", List.of("胸部"), 90, List.of(), List.of()));
    }
    private static WorkoutPlanDraft draft(long exerciseId, List<String> assumptions) {
        var exercise = new WorkoutPlanExerciseRequest(exerciseId, 3, 8, 12, null, 90, null, null);
        var days = List.of(1, 3, 5).stream().map(day ->
                new WorkoutPlanDayRequest(day, "测试训练日", 30, null, List.of(exercise))).toList();
        return new WorkoutPlanDraft(new WorkoutPlanCreateRequest("验收训练草稿", "MUSCLE_GAIN", START,
                START.plusDays(6), 1, 3, days), List.of(), assumptions);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = AgentMessageMapper.class)
    @Import({AgentMessageService.class, AgentRunService.class, AgentRunTransactionService.class, AgentMessageRequestFingerprint.class,
            AgentRunOrchestrator.class, ExercisePreferencePreviewService.class, WorkoutPlanDraftGenerator.class, AgentTaskTestConfiguration.class})
    static class TestConfiguration {
        @Bean DataSource dataSource() {
            return new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        }
        @Bean(initMethod = "migrate") Flyway flyway(DataSource source) { return Flyway.configure().dataSource(source).load(); }
        @Bean SqlSessionFactory sqlSessionFactory(DataSource source, Flyway flyway) throws Exception {
            new JdbcTemplate(source).update("INSERT IGNORE INTO sys_user (id,account,password_hash,display_name) VALUES (?, 'draft_flow_test','unused','测试用户')", USER);
            MybatisConfiguration configuration = new MybatisConfiguration();
            configuration.setMapUnderscoreToCamelCase(true);
            MybatisSqlSessionFactoryBean factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(source);
            factory.setConfiguration(configuration);
            return factory.getObject();
        }
        @Bean PlatformTransactionManager transactionManager(DataSource source) { return new DataSourceTransactionManager(source); }
        @Bean JdbcTemplate jdbcTemplate(DataSource source) { return new JdbcTemplate(source); }
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
        @Bean(destroyMethod = "close") ValidatorFactory validatorFactory() { return Validation.buildDefaultValidatorFactory(); }
        @Bean WorkoutPlanDraftValidator validator(ValidatorFactory factory) { return new WorkoutPlanDraftValidator(factory.getValidator()); }
        @Bean WorkoutPlanPromptBuilder workoutPrompt(JsonMapper mapper) { return new WorkoutPlanPromptBuilder(mapper); }
        @Bean AgentPromptBuilder promptBuilder() { return new AgentPromptBuilder(); }
        @Bean AgentModelGateway gateway() { return mock(AgentModelGateway.class); }
        // This fixture tests orchestration/persistence; the real tool loop has separate integration tests.
        @Bean AgentQaModelGateway qaGateway(AgentModelGateway gateway) {
            return (prompt, requirement, context) -> gateway.stream(prompt);
        }
        @Bean HealthCoachContextLoader contextLoader() { return mock(HealthCoachContextLoader.class); }
        @Bean AgentConversationHistoryLoader historyLoader() { return mock(AgentConversationHistoryLoader.class); }
        @Bean AgentIntentClassifier classifier() { return mock(AgentIntentClassifier.class); }
        @Bean WorkoutPlanRequirementsResolver resolver() { return mock(WorkoutPlanRequirementsResolver.class); }
        @Bean WorkoutExerciseCandidateLoader candidateLoader() { return mock(WorkoutExerciseCandidateLoader.class); }
        @Bean RefreshTokenService refreshTokenService() { return mock(RefreshTokenService.class); }
    }
}
