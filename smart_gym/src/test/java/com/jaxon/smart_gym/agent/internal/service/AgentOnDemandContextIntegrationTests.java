package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import javax.sql.DataSource;

import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;
import com.jaxon.smart_gym.agent.internal.context.HealthCoachContextLoader;
import com.jaxon.smart_gym.agent.internal.domain.*;
import com.jaxon.smart_gym.agent.internal.dto.*;
import com.jaxon.smart_gym.agent.internal.gateway.AgentModelGateway;
import com.jaxon.smart_gym.agent.internal.gateway.AgentQaModelGateway;
import com.jaxon.smart_gym.agent.internal.mapper.AgentMessageMapper;
import com.jaxon.smart_gym.agent.internal.model.*;
import com.jaxon.smart_gym.agent.internal.prompt.AgentIntentPromptBuilder;
import com.jaxon.smart_gym.agent.internal.prompt.AgentPromptBuilder;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.identity.internal.service.RefreshTokenService;

import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 实际历史读取、分类校验、事务、租约、MyBatis 与 MySQL；仅模型和健康资料读取使用替身。 */
@Testcontainers
@SpringJUnitConfig(AgentOnDemandContextIntegrationTests.TestConfiguration.class)
class AgentOnDemandContextIntegrationTests {
    private static final long USER = 97501L;
    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4").withDatabaseName("agent_context_test");
    @Autowired AgentRunOrchestrator orchestrator;
    @Autowired AgentTaskWorker worker;
    @Autowired KnowledgeRetriever knowledgeRetriever;
    @Autowired AgentRunTransactionService transactions;
    @Autowired AgentRunService runs;
    @Autowired AgentTaskService tasks;
    @Autowired AgentModelGateway gateway;
    @Autowired HealthCoachContextLoader loader;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper mapper;
    private String conversation;

    @BeforeEach
    void setUp() {
        reset(gateway, loader);
        conversation = "conv_context_" + UUID.randomUUID();
        jdbc.update("INSERT INTO agent_conversation(id,user_id,title) VALUES (?,?,'按需加载验收')", conversation, USER);
        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class))).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive(), "分类不应持有数据库事务");
            AgentPrompt prompt = call.getArgument(0);
            assertNull(prompt.context(), "分类只需消息和历史");
            return qa(QaContextRequirement.NONE);
        });
        when(gateway.stream(any())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive(), "问答不应持有数据库事务");
            return Flux.just(new AgentModelChunk("隔离验收回答"));
        });
    }

    @Test
    void genericQuestionCompletesWithHistoryOnlyAndNoHealthReadOrStep() {
        when(loader.load(anyLong(), any(), anyString())).thenThrow(new IllegalStateException("通用问答不允许读健康资料"));
        var request = request("一个鸡蛋多少热量？");
        var result = execute(request);
        assertCompleted(result);
        verifyNoInteractions(loader);
        assertEquals(0, count("SELECT COUNT(*) FROM member_profile WHERE user_id=?", USER));
        assertEquals(Set.of("contextScope", "historyMessageCount", "historyCharacterCount",
                "candidateMessageCount", "discardedMessageCount", "candidateLimitReached",
                "messageLimitReached", "characterLimitReached"), fields(stepOutput(result.runId(), "LOAD_CONTEXT")));
        var historyOutput = stepOutput(result.runId(), "LOAD_CONTEXT");
        assertEquals(0, historyOutput.get("historyCharacterCount").longValue());
        assertEquals(0, historyOutput.get("candidateMessageCount").intValue());
        assertEquals(0, historyOutput.get("discardedMessageCount").intValue());
        assertFalse(historyOutput.get("candidateLimitReached").booleanValue());
        assertFalse(historyOutput.get("messageLimitReached").booleanValue());
        assertFalse(historyOutput.get("characterLimitReached").booleanValue());
        assertHistoryStep(result.runId(), 0);
        assertEquals("NONE", stepOutput(result.runId(), "INTENT_DETECTION").get("qaContextRequirement").asString());
        assertEquals(0, count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node='LOAD_HEALTH_CONTEXT'", result.runId()));
        assertEquals(1, count("SELECT COUNT(*) FROM agent_message WHERE run_id=? AND role='ASSISTANT'", result.runId()));
        assertEquals(result.assistantMessageId(), jdbc.queryForObject(
                "SELECT id FROM agent_message WHERE run_id=? AND role='ASSISTANT'", String.class, result.runId()));
        verify(gateway).generateStructured(any(), eq(AgentIntentDecision.class));
        verify(gateway).stream(any());
    }

    @Test
    void personalFollowupKeepsRealHistoryAndSkipsEagerProfileLoading() {
        var first = execute(request("什么是渐进超负荷？"));
        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class))).thenReturn(qa(QaContextRequirement.USER_DATA));
        when(loader.load(anyLong(), any(), anyString())).thenThrow(new AssertionError("QA must not preload"));
        var second = execute(request("那按我保存的档案呢？"));
        assertCompleted(second);
        assertHistoryStep(second.runId(), 2);
        verifyNoInteractions(loader);
        assertEquals(0, count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node='LOAD_HEALTH_CONTEXT'", second.runId()));
        assertEquals("USER_DATA", stepOutput(second.runId(), "INTENT_DETECTION").get("qaContextRequirement").asString());
        var classification = org.mockito.ArgumentCaptor.forClass(AgentPrompt.class);
        verify(gateway, times(2)).generateStructured(classification.capture(), eq(AgentIntentDecision.class));
        var last = classification.getAllValues().getLast();
        assertNull(last.context());
        assertEquals(List.of("什么是渐进超负荷？", first.content()), last.history().stream().map(AgentChatMessage::content).toList());
        var answer = org.mockito.ArgumentCaptor.forClass(AgentPrompt.class);
        verify(gateway, times(2)).stream(answer.capture());
        assertNull(answer.getAllValues().getLast().context());
        assertEquals(last.history(), answer.getAllValues().getLast().history());
        assertFalse(answer.getAllValues().getLast().systemPrompt().contains("本轮已读取的用户健康资料"));
    }

    @Test
    void clarificationPersistsWithoutHealthOrAnswerModel() {
        var decision = new AgentIntentDecision(null, true, "你希望修改什么内容？", null);
        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class))).thenReturn(decision);
        var result = execute(request("帮我改一下"));
        assertCompleted(result);
        verifyNoInteractions(loader);
        verify(gateway, never()).stream(any());
        assertEquals(0, count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node='LOAD_HEALTH_CONTEXT'", result.runId()));
        assertHistoryStep(result.runId(), 0);
        assertTrue(stepOutput(result.runId(), "INTENT_DETECTION").get("qaContextRequirement").isNull());
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "exception"})
    void requiredHealthFailurePersistsFailedStageAndTaskWithoutAssistantMessage(String mode) {
        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class))).thenReturn(new AgentIntentDecision(AgentIntent.WORKOUT_PLAN, false, null, null));
        if (mode.equals("exception")) when(loader.load(anyLong(), any(), anyString())).thenThrow(new IllegalStateException("合成健康资料加载故障"));
        var error = assertThrows(BusinessException.class, () -> execute(request("根据保存的资料分析")));
        assertEquals("AGENT_EXECUTION_FAILED", error.getCode());
        String runId = onlyRun();
        assertFailed(runId, "AGENT_EXECUTION_FAILED", "LOAD_HEALTH_CONTEXT");
        assertEquals(1, count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node='INTENT_DETECTION' AND status='SUCCESS'", runId));
        assertEquals(0, count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node='LOAD_HEALTH_CONTEXT' AND status='SUCCESS'", runId));
        verify(gateway, never()).stream(any());
    }

    @Test
    void missingQaRequirementFailsClassificationBeforeReadingHealthOrAnswering() {
        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class))).thenReturn(new AgentIntentDecision(AgentIntent.FITNESS_QA, false, null, null));
        assertEquals("AGENT_OUTPUT_INVALID", assertThrows(BusinessException.class, () -> execute(request("通用问题"))).getCode());
        assertFailed(onlyRun(), "AGENT_OUTPUT_INVALID", "INTENT_DETECTION");
        verifyNoInteractions(loader);
        verify(gateway, never()).stream(any());
        assertEquals(0, count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node='LOAD_HEALTH_CONTEXT'", onlyRun()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"date", "timezone"})
    void submissionRejectsInvalidMetadataBeforeCreatingRunOrCallingClassifier(String invalid) {
        var context = invalid.equals("date") ? new SendMessageRequest.MessageContext("2026-02-30", "UTC")
                : new SendMessageRequest.MessageContext("2026-11-21", "Mars/Olympus");
        var request = new SendMessageRequest("一个鸡蛋多少热量？", UUID.randomUUID().toString(), context);
        // 同步提交先经过已有指纹校验，两类元数据错误均为 VALIDATION_ERROR。
        // 编排内部的 INVALID_TIMEZONE 只用于已进入 executeStarted 的防御性校验。
        var error = assertThrows(BusinessException.class, () -> execute(request));
        assertEquals("VALIDATION_ERROR", error.getCode());
        assertEquals(org.springframework.http.HttpStatus.UNPROCESSABLE_CONTENT, error.getStatus());
        assertEquals(0, count("SELECT COUNT(*) FROM agent_run WHERE conversation_id=?", conversation));
        assertEquals(0, count("SELECT COUNT(*) FROM agent_message WHERE conversation_id=?", conversation));
        verifyNoInteractions(loader, gateway);
    }

    @ParameterizedTest
    @EnumSource(QaContextRequirement.class)
    void repeatedMessageReplaysExistingRunWithoutReclassificationOrExtraReads(QaContextRequirement requirement) {
        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class))).thenReturn(qa(requirement));
        when(loader.load(anyLong(), any(), anyString())).thenReturn(health());
        var request = request("幂等问答验收");
        var first = execute(request);
        var second = execute(request);
        assertEquals(first.runId(), second.runId());
        assertEquals(first.assistantMessageId(), second.assistantMessageId());
        assertEquals(AgentRunStatus.COMPLETED, second.status());
        verify(gateway).generateStructured(any(), eq(AgentIntentDecision.class));
        verify(gateway).stream(any());
        verifyNoInteractions(loader);
        assertEquals(1, count("SELECT COUNT(*) FROM agent_run WHERE conversation_id=?", conversation));
        assertEquals(2, count("SELECT COUNT(*) FROM agent_message WHERE conversation_id=?", conversation));
    }

    @ParameterizedTest
    @ValueSource(strings = {"message", "character", "candidate"})
    void historyAuditPersistsRealWindowCountsAndLimitsWithoutHistoryText(String limit) {
        int turns = limit.equals("candidate") ? 41 : limit.equals("message") ? 12 : 1;
        String question = limit.equals("character") ? "合成私密历史".repeat(2401) : "合成私密问";
        String answer = "合成私密答";
        for (int turn = 1; turn <= turns; turn++) {
            String oldRun = "history_" + UUID.randomUUID();
            insertHistoryMessage(oldRun, turn * 2 - 1, "USER", question);
            insertHistoryMessage(oldRun, turn * 2, "ASSISTANT", answer);
        }
        var result = execute(request("当前通用问题"));
        assertCompleted(result);
        var output = stepOutput(result.runId(), "LOAD_CONTEXT");
        int expectedMessages = limit.equals("character") ? 0 : 20;
        int expectedCandidates = limit.equals("candidate") ? 80 : turns * 2;
        assertEquals(expectedMessages, output.get("historyMessageCount").intValue());
        assertEquals((long) (question.length() + answer.length()) * expectedMessages / 2,
                output.get("historyCharacterCount").longValue());
        assertEquals(expectedCandidates, output.get("candidateMessageCount").intValue());
        assertEquals(expectedCandidates - expectedMessages, output.get("discardedMessageCount").intValue());
        assertEquals(limit.equals("candidate"), output.get("candidateLimitReached").booleanValue());
        assertEquals(!limit.equals("character"), output.get("messageLimitReached").booleanValue());
        assertEquals(limit.equals("character"), output.get("characterLimitReached").booleanValue());
        assertEquals(Set.of("contextScope", "historyMessageCount", "historyCharacterCount",
                "candidateMessageCount", "discardedMessageCount", "candidateLimitReached",
                "messageLimitReached", "characterLimitReached"), fields(output));
        assertFalse(output.toString().contains("合成私密"));
        assertFalse(output.has("messages"));
        assertFalse(output.has("userId"));
        assertFalse(output.has("requestMessageId"));
        var prompt = org.mockito.ArgumentCaptor.forClass(AgentPrompt.class);
        verify(gateway).stream(prompt.capture());
        assertEquals(expectedMessages, prompt.getValue().history().size());
        assertEquals("当前通用问题", prompt.getValue().userMessage());
        verifyNoInteractions(loader);
    }

    @Test
    void queuedRunUsesItsOwnAnchorAndOneSnapshotAcrossClassificationQaAndReplay() {
        var first = execute(request("唯一历史问题"));
        var currentRequest = request("本轮唯一问题");
        var current = transactions.start(USER, conversation, currentRequest);
        assertCompleted(execute(request("后发且已完成的问题")));
        clearInvocations(gateway);
        var expectedHistory = List.of(new AgentChatMessage(AgentMessageRole.USER, "唯一历史问题"),
                new AgentChatMessage(AgentMessageRole.ASSISTANT, first.content()));
        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class))).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            AgentPrompt prompt = call.getArgument(0);
            assertEquals(expectedHistory, prompt.history());
            assertEquals(currentRequest.content(), prompt.userMessage());
            jdbc.update("UPDATE agent_message SET content='分类后被修改的旧文本' WHERE conversation_id=? AND sequence_no=1", conversation);
            return qa(QaContextRequirement.NONE);
        });
        when(gateway.stream(any())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            AgentPrompt prompt = call.getArgument(0);
            assertEquals(expectedHistory, prompt.history(), "后续阶段必须复用已选窗口，不能重新读出变化的文本");
            assertEquals(currentRequest.content(), prompt.userMessage());
            assertFalse(prompt.history().stream().anyMatch(message -> message.content().equals(currentRequest.content())));
            return Flux.just(new AgentModelChunk("快照验收回答"));
        });
        var claim = tasks.tryClaim(current.run().getId());
        assertNotNull(claim);
        var result = orchestrator.executeStarted(new AgentTaskExecution(claim.run(), claim.lease(), currentRequest), AgentRunEventSink.NOOP);
        assertCompleted(result);
        assertEquals(2, stepOutput(result.runId(), "LOAD_CONTEXT").get("candidateMessageCount").intValue());
        var replay = execute(currentRequest);
        assertEquals(result.runId(), replay.runId());
        assertEquals(result.assistantMessageId(), replay.assistantMessageId());
        assertEquals("快照验收回答", replay.content());
        verify(gateway).generateStructured(any(), eq(AgentIntentDecision.class));
        verify(gateway).stream(any());
        verifyNoInteractions(loader);
        assertEquals(1, count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node='LOAD_CONTEXT'", result.runId()));
    }

    private void insertHistoryMessage(String run, int sequence, String role, String content) {
        jdbc.update("INSERT INTO agent_message(id,conversation_id,run_id,sequence_no,role,content) VALUES (?,?,?,?,?,?)",
                "msg_" + UUID.randomUUID(), conversation, run, sequence, role, content);
        jdbc.update("UPDATE agent_conversation SET last_message_sequence=GREATEST(last_message_sequence,?) WHERE id=?", sequence, conversation);
    }

    @Test
    void lostLeaseBeforeSavingIntentPreventsHealthReadAndFurtherRunWrites() {
        var request = request("根据我保存的档案分析");
        var started = transactions.start(USER, conversation, request);
        var claim = tasks.tryClaim(started.run().getId());
        assertNotNull(claim);
        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class))).thenAnswer(call -> {
            jdbc.update("UPDATE agent_run_task SET lease_until=DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 1 SECOND) WHERE run_id=?", claim.run().getId());
            return qa(QaContextRequirement.USER_DATA);
        });
        assertThrows(AgentExecutionLostException.class, () -> orchestrator.executeStarted(
                new AgentTaskExecution(claim.run(), claim.lease(), request), AgentRunEventSink.NOOP));
        verifyNoInteractions(loader);
        verify(gateway, never()).stream(any());
        assertEquals(AgentRunStatus.RUNNING, runs.getDetail(USER, claim.run().getId()).status());
        assertEquals(0, count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node IN ('INTENT_DETECTION','LOAD_HEALTH_CONTEXT')", claim.run().getId()));
        assertEquals(0, count("SELECT COUNT(*) FROM agent_message WHERE run_id=? AND role='ASSISTANT'", claim.run().getId()));
        assertTrue(tasks.expire(claim.run().getId()), "由既有过期任务机制结束失租执行");
        assertEquals(AgentRunStatus.FAILED, runs.getDetail(USER, claim.run().getId()).status());
    }

    static Stream<Arguments> knowledgeQueries() {
        return Stream.of(
                Arguments.of("什么是渐进超负荷？", "力量训练的渐进超负荷"),
                Arguments.of("怎么知道该加重量了？", "力量训练的渐进超负荷"),
                Arguments.of("训练热身一般多长？", "运动前热身和运动后放松"),
                Arguments.of("跑步前怎么暖身？", "运动前热身和运动后放松"),
                Arguments.of("训练前该怎么吃？", "训练前饮食与用餐时间"),
                Arguments.of("吃完饭隔多久才能去练？", "训练前饮食与用餐时间"),
                Arguments.of("什么是说话测试？", "用说话测试判断有氧运动强度"),
                Arguments.of("跑步时还能唱歌算什么强度？", "用说话测试判断有氧运动强度"),
                Arguments.of("成年人运动频率怎么安排？", "成年人的运动频率与力量训练建议"),
                Arguments.of("一周该安排几次力量训练？", "成年人的运动频率与力量训练建议"));
    }

    @ParameterizedTest
    @MethodSource("knowledgeQueries")
    void mysqlFindsExpectedPublicDocument(String question, String title) {
        var hits = knowledgeRetriever.findForQuestion(question);
        assertFalse(hits.isEmpty());
        assertTrue(hits.size() <= 3);
        assertEquals(title, hits.getFirst().source().title());
        assertTrue(hits.getFirst().source().sourceUrl().startsWith("https://"));
    }

    @Test
    void mysqlFiltersUnavailableDocumentsAndReturnsEmptyForUnrelatedQuestions() {
        assertTrue(knowledgeRetriever.findForQuestion("一个鸡蛋有多少热量？").isEmpty());
        assertTrue(knowledgeRetriever.findForQuestion("最近天气怎么样？").isEmpty());
        long documentId = knowledgeRetriever.findForQuestion("怎么做训练热身？").getFirst().source().documentId();
        jdbc.update("UPDATE knowledge_document SET status='DRAFT' WHERE id=?", documentId);
        try {
            assertTrue(knowledgeRetriever.findForQuestion("怎么做训练热身？").isEmpty());
        } finally {
            jdbc.update("UPDATE knowledge_document SET status='PUBLISHED' WHERE id=?", documentId);
        }
        jdbc.update("UPDATE knowledge_chunk SET status='DISABLED' WHERE document_id=?", documentId);
        try {
            assertTrue(knowledgeRetriever.findForQuestion("怎么做训练热身？").isEmpty());
        } finally {
            jdbc.update("UPDATE knowledge_chunk SET status='INDEXED' WHERE document_id=?", documentId);
        }
    }

    @Test
    void answerPublishesOnlyStoredSourcesAndReplayDoesNotRetrieveAgain() {
        var request = request("怎么知道该加重量了？");
        var started = transactions.start(USER, conversation, request);
        String runId = started.run().getId();
        when(gateway.stream(any())).thenReturn(Flux.just(new AgentModelChunk("模拟回答，虚构来源 ID 999999")));
        List<String> eventNames = new ArrayList<>();
        List<AgentRunEventSink.Source> emitted = new ArrayList<>();
        worker.execute(USER, runId, (name, event) -> {
            eventNames.add(name);
            if (event instanceof AgentRunEventSink.Source source) {
                assertEquals(AgentRunStatus.COMPLETED, runs.getDetail(USER, runId).status());
                emitted.add(source);
            }
        }, () -> {});

        var result = execute(request);
        assertCompleted(result);
        assertEquals(List.of("力量训练的渐进超负荷"), result.detail().sources().stream()
                .map(KnowledgeSourceRef::title).toList());
        assertEquals(LocalDate.of(2026, 3, 17), result.detail().sources().getFirst().publishedAt());
        assertEquals(List.of(new AgentRunEventSink.Source(runId, result.detail().sources())), emitted);
        assertTrue(eventNames.indexOf("source") < eventNames.indexOf("done"));
        assertEquals(result.detail().sources(), runs.getDetail(USER, runId).sources());
        assertThrows(BusinessException.class, () -> runs.getDetail(USER + 1, runId));
        verify(gateway).stream(argThat(prompt -> prompt.userMessage().contains("【供查阅的公共知识摘录】")
                && prompt.userMessage().contains("逐步提高阻力训练的挑战")));
        verifyNoInteractions(loader);
    }

    @Test
    void personalQuestionWithKnownTopicDoesNotUseKnowledge() {
        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class))).thenReturn(qa(QaContextRequirement.USER_DATA));
        var result = execute(request("根据我的档案，怎么判断什么时候该加重量？"));
        assertCompleted(result);
        assertTrue(result.detail().sources().isEmpty());
        verify(gateway).stream(argThat(prompt -> !prompt.userMessage().contains("【供查阅的公共知识摘录】")));
        verifyNoInteractions(loader);
    }

    @Test
    void unsuccessfulAnswerDoesNotPublishOrPersistSources() {
        var started = transactions.start(USER, conversation, request("怎么知道该加重量了？"));
        String runId = started.run().getId();
        when(gateway.stream(any())).thenReturn(Flux.error(new IllegalStateException("synthetic model failure")));
        List<String> eventNames = new ArrayList<>();
        worker.execute(USER, runId, (name, event) -> eventNames.add(name), () -> {});
        assertTrue(eventNames.contains("error"));
        assertFalse(eventNames.contains("source"));
        assertEquals(AgentRunStatus.FAILED, runs.getDetail(USER, runId).status());
        assertTrue(runs.getDetail(USER, runId).sources().isEmpty());
    }

    private AgentRunExecutionResponse execute(SendMessageRequest request) { return orchestrator.execute(USER, conversation, request); }
    private SendMessageRequest request(String content) {
        return new SendMessageRequest(content, UUID.randomUUID().toString(), new SendMessageRequest.MessageContext("2026-11-21", "Asia/Shanghai"));
    }
    private AgentIntentDecision qa(QaContextRequirement requirement) { return new AgentIntentDecision(AgentIntent.FITNESS_QA, false, null, requirement); }
    private HealthCoachContext health() {
        return new HealthCoachContext(USER, LocalDate.of(2026, 11, 21), "Asia/Shanghai", "MALE", 28,
                new BigDecimal("170"), new BigDecimal("66.6"), "BEGINNER", 3, 45, List.of("测试目标"),
                List.of(new HealthCoachContext.HealthConstraintSnapshot("PAIN", "合成部位", "LOW", "合成限制")),
                true, List.of(new HealthCoachContext.EquipmentSnapshot(2L, "哑铃", 2)), List.of(1L));
    }
    private JsonNode stepOutput(String runId, String node) {
        return mapper.readTree(jdbc.queryForObject("SELECT output_json FROM agent_step WHERE run_id=? AND node=? AND status='SUCCESS'", String.class, runId, node));
    }
    private Set<String> fields(JsonNode node) {
        return node.properties().stream().map(java.util.Map.Entry::getKey).collect(java.util.stream.Collectors.toSet());
    }
    private void assertHistoryStep(String runId, int expectedCount) {
        var output = stepOutput(runId, "LOAD_CONTEXT");
        assertEquals("HISTORY", output.get("contextScope").asString());
        assertEquals(expectedCount, output.get("historyMessageCount").intValue());
    }
    private void assertCompleted(AgentRunExecutionResponse result) {
        assertEquals(AgentRunStatus.COMPLETED, result.status());
        assertEquals(AgentRunStatus.COMPLETED, runs.getDetail(USER, result.runId()).status());
        assertEquals("SUCCEEDED", jdbc.queryForObject("SELECT state FROM agent_run_task WHERE run_id=?", String.class, result.runId()));
        assertNotNull(result.assistantMessageId());
        assertNotNull(result.detail().completedAt());
    }
    private void assertFailed(String runId, String code, String node) {
        var detail = runs.getDetail(USER, runId);
        assertEquals(AgentRunStatus.FAILED, detail.status());
        assertEquals(code, detail.errorCode());
        assertNotNull(detail.completedAt());
        assertEquals("FAILED", jdbc.queryForObject("SELECT state FROM agent_run_task WHERE run_id=?", String.class, runId));
        assertEquals(1, count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node=? AND status='FAILED'", runId, node));
        assertEquals(0, count("SELECT COUNT(*) FROM agent_message WHERE run_id=? AND role='ASSISTANT'", runId));
    }
    private String onlyRun() { return jdbc.queryForObject("SELECT id FROM agent_run WHERE conversation_id=?", String.class, conversation); }
    private int count(String sql, Object... args) { return jdbc.queryForObject(sql, Integer.class, args); }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = AgentMessageMapper.class)
    @Import({AgentMessageService.class, AgentRunService.class, AgentRunTransactionService.class, AgentTaskWorker.class,
            AgentMessageRequestFingerprint.class, AgentRunOrchestrator.class, ExercisePreferencePreviewService.class, AgentConversationHistoryLoader.class, AgentHistoryWindowPolicy.class,
            AgentIntentClassifier.class, AgentIntentPromptBuilder.class, AgentPromptBuilder.class, AgentTaskTestConfiguration.class})
    static class TestConfiguration {
        @Bean DataSource dataSource() { return new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()); }
        @Bean(initMethod = "migrate") Flyway flyway(DataSource source) { return Flyway.configure().dataSource(source).load(); }
        @Bean SqlSessionFactory sqlSessionFactory(DataSource source, Flyway flyway) throws Exception {
            new JdbcTemplate(source).update("INSERT IGNORE INTO sys_user(id,account,password_hash,display_name) VALUES (?,'context_test','unused','合成验收用户')", USER);
            var configuration = new MybatisConfiguration();
            configuration.setMapUnderscoreToCamelCase(true);
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(source); factory.setConfiguration(configuration);
            return factory.getObject();
        }
        @Bean PlatformTransactionManager transactionManager(DataSource source) { return new DataSourceTransactionManager(source); }
        @Bean JdbcTemplate jdbcTemplate(DataSource source) { return new JdbcTemplate(source); }
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
        @Bean AgentModelGateway gateway() { return mock(AgentModelGateway.class); }
        // This fixture tests orchestration/persistence; the real tool loop has separate integration tests.
        @Bean AgentQaModelGateway qaGateway(AgentModelGateway gateway) {
            return (prompt, requirement, context) -> gateway.stream(prompt);
        }
        @Bean HealthCoachContextLoader loader() { return mock(HealthCoachContextLoader.class); }
        @Bean WorkoutPlanRequirementsResolver resolver() { return mock(WorkoutPlanRequirementsResolver.class); }
        @Bean WorkoutExerciseCandidateLoader candidates() { return mock(WorkoutExerciseCandidateLoader.class); }
        @Bean WorkoutPlanDraftGenerator drafts() { return mock(WorkoutPlanDraftGenerator.class); }
        @Bean WorkoutPlanDraftValidator validator() { return mock(WorkoutPlanDraftValidator.class); }
        @Bean RefreshTokenService refreshTokenService() { return mock(RefreshTokenService.class); }
    }
}
