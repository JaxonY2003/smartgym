package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static com.jaxon.smart_gym.agent.internal.support.QaToolTestModel.*;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import javax.sql.DataSource;

import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.mysql.MySQLContainer;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.jaxon.smart_gym.agent.internal.config.AgentQaToolConfig;
import com.jaxon.smart_gym.agent.internal.context.*;
import com.jaxon.smart_gym.agent.internal.domain.*;
import com.jaxon.smart_gym.agent.internal.dto.*;
import com.jaxon.smart_gym.agent.internal.gateway.*;
import com.jaxon.smart_gym.agent.internal.mapper.AgentMessageMapper;
import com.jaxon.smart_gym.agent.internal.model.*;
import com.jaxon.smart_gym.agent.internal.prompt.*;
import com.jaxon.smart_gym.agent.internal.support.QaToolTestModel;
import com.jaxon.smart_gym.agent.internal.tool.*;
import com.jaxon.smart_gym.common.config.MybatisPlusConfig;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.identity.internal.service.RefreshTokenService;
import com.jaxon.smart_gym.training.internal.mapper.ExerciseMapper;
import com.jaxon.smart_gym.workout.internal.mapper.WorkoutSessionMapper;
import com.jaxon.smart_gym.workout.internal.service.WorkoutService;

import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Actual QA gateway/Advisor/tool/guard/query/transactions/Run persistence; all model responses are local. */
@Testcontainers
@SpringJUnitConfig(AgentQaToolFlowIntegrationTests.TestConfiguration.class)
class AgentQaToolFlowIntegrationTests {
    private static final long USER = 98501L, OTHER = 98502L;
    private static final String ARGS = "{\"lookbackDays\":7,\"limit\":5}";
    @Container static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName("agent_qa_tool_flow_test").withCommand("--skip-log-bin");
    @Autowired AgentRunOrchestrator orchestrator;
    @Autowired AgentRunTransactionService transactions;
    @Autowired AgentRunService runs;
    @Autowired AgentTaskService tasks;
    @Autowired AgentTaskRunner runner;
    @Autowired AgentToolCallService toolCalls;
    @Autowired com.jaxon.smart_gym.agent.internal.mapper.AgentToolCallMapper toolCallMapper;
    @Autowired AgentModelGateway plain;
    @Autowired HealthCoachContextLoader healthLoader;
    @Autowired QaToolTestModel model;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper mapper;
    private String conversation;

    @BeforeEach
    void prepareSyntheticData() {
        reset(plain, healthLoader);
        model.prompts.clear();
        model.handler = p -> Flux.just(responses(p).isEmpty() ? tool(ARGS)
                : text("近期已完成" + toolData(p).get("total").longValue() + "次训练"));
        when(plain.generateStructured(any(), eq(AgentIntentDecision.class))).thenReturn(qa(QaContextRequirement.RECENT_WORKOUTS));
        when(plain.stream(any())).thenReturn(Flux.just(new AgentModelChunk("普通问答结果")));
        when(healthLoader.load(anyLong(), any(), anyString())).thenReturn(health());
        conversation = "conv_tool_flow_" + UUID.randomUUID();
        jdbc.update("INSERT INTO agent_conversation(id,user_id,title) VALUES (?,?,'工具闭环验收')", conversation, USER);
        jdbc.update("DELETE FROM workout_session WHERE user_id IN (?,?)", USER, OTHER);
        session(USER, "COMPLETED", 1);
        session(USER, "COMPLETED", 2);
        session(USER, "COMPLETED", 40);
        session(USER, "IN_PROGRESS", 1);
        session(OTHER, "COMPLETED", 1);
        for (long owner : List.of(USER, OTHER)) {
            for (String table : List.of("member_profile", "training_goal", "body_metric", "health_constraint", "user_equipment", "user_equipment_config"))
                jdbc.update("DELETE FROM " + table + " WHERE user_id=?", owner);
            jdbc.update("INSERT INTO member_profile(user_id,gender,birth_date,height_cm,weight_kg,training_experience,weekly_training_days,max_session_minutes,medical_notice,note) VALUES (?,'FEMALE','1998-11-23',168,70,'BEGINNER',4,45,'private-medical-marker','private-profile-note')", owner);
            jdbc.update("INSERT INTO training_goal(user_id,goal_type,status) VALUES (?,?,'ACTIVE')", owner, owner == USER ? "STRENGTH" : "OTHER_PRIVATE_GOAL");
            jdbc.update("INSERT INTO body_metric(user_id,measured_at,weight_kg,note) VALUES (?,'2026-11-21 09:30:00',?,'private-metric-note')", owner, owner == USER ? "68.25" : "99.99");
            jdbc.update("INSERT INTO health_constraint(user_id,constraint_type,description,active) VALUES (?,'INJURY',?,1)", owner, owner == USER ? "private-own-constraint" : "private-other-constraint");
        }
    }

    @Test
    void recentWorkoutQuestionQueriesOwnedCompletedSessionsWithoutHealthLoadingAndPersistsOneAnswer() {
        var before = workoutSnapshot();
        var events = new ArrayList<Object>();
        var request = request();
        var result = executeWithEvents(request, (name, data) -> events.add(data));
        assertCompleted(result, "近期已完成2次训练");
        verifyNoInteractions(healthLoader);
        verify(plain, never()).stream(any());
        assertEquals(2, model.prompts.size());
        var data = toolData(model.prompts.getLast());
        assertEquals(2, data.get("total").intValue());
        assertEquals(2, data.get("returnedCount").intValue());
        assertFalse(data.get("truncated").asBoolean());
        assertEquals("COMPLETED", data.get("sessionStatus").asString());
        assertEquals("UTC", data.get("queryTimezone").asString());
        var runDate = jdbc.queryForObject("SELECT DATE(created_at) FROM agent_run WHERE id=?", java.sql.Date.class, result.runId()).toLocalDate();
        assertEquals(runDate.toString(), data.get("to").asString());
        assertEquals(runDate.minusDays(6).toString(), data.get("from").asString());
        assertNotEquals("2099-01-01", data.get("to").asString(), "request targetDate must not choose the query reference date");
        for (JsonNode item : data.get("items")) {
            assertEquals(USER, jdbc.queryForObject("SELECT user_id FROM workout_session WHERE id=?", Long.class, item.get("sessionId").longValue()));
        }
        assertEquals("近期已完成2次训练", events.stream().filter(AgentRunEventSink.Token.class::isInstance)
                .map(AgentRunEventSink.Token.class::cast).map(AgentRunEventSink.Token::content).collect(java.util.stream.Collectors.joining()));
        assertEquals(before, workoutSnapshot(), "tool loop must leave workout data unchanged");
        assertEquals(0, count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node='LOAD_HEALTH_CONTEXT'", result.runId()));
        var trace = runs.getDetail(USER, result.runId()).toolCalls();
        assertEquals(1, trace.size());
        assertEquals("success", trace.getFirst().status());
        assertTrue(trace.getFirst().summary().contains("共 2 条，返回 2 条"));
        assertEquals(List.of("running", "success"), events.stream().filter(AgentToolCallResponse.class::isInstance)
                .map(AgentToolCallResponse.class::cast).map(AgentToolCallResponse::status).toList());
        assertTrue(trace.getFirst().durationMs() >= 0);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void mixedQuestionReadsBothRealToolsInEitherOrderWithoutPreloading(boolean profileFirst) {
        when(plain.generateStructured(any(), eq(AgentIntentDecision.class))).thenReturn(qa(QaContextRequirement.USER_DATA_AND_RECENT_WORKOUTS));
        var names = profileFirst ? List.of(FitnessProfileTools.TOOL_NAME, RecentWorkoutTools.TOOL_NAME)
                : List.of(RecentWorkoutTools.TOOL_NAME, FitnessProfileTools.TOOL_NAME);
        model.handler = p -> {
            int count = responses(p).size();
            if (count == 2) {
                var profile = namedToolData(p, FitnessProfileTools.TOOL_NAME);
                var workouts = namedToolData(p, RecentWorkoutTools.TOOL_NAME);
                return Flux.just(text("档案目标每周" + profile.path("weeklyTrainingDays").intValue()
                        + "天，区间内训练记录" + workouts.path("total").intValue() + "条"));
            }
            String name = names.get(count);
            return Flux.just(tools(name, name.equals(FitnessProfileTools.TOOL_NAME) ? "{}" : ARGS, 1));
        };
        var events = new ArrayList<Object>();
        var result = executeWithEvents(request(), (name, data) -> events.add(data));
        assertCompleted(result, "档案目标每周4天，区间内训练记录2条");
        verifyNoInteractions(healthLoader);
        assertEquals(0, count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node='LOAD_HEALTH_CONTEXT'", result.runId()));
        assertFalse(model.prompts.getFirst().getSystemMessage().getText().contains("68.25"));
        var traces = runs.getDetail(USER, result.runId()).toolCalls();
        assertEquals(names, traces.stream().map(AgentToolCallResponse::tool).toList());
        assertEquals(2, traces.stream().map(AgentToolCallResponse::toolCallId).distinct().count());
        assertTrue(traces.stream().allMatch(c -> c.status().equals("success")));
        assertEquals(4, events.stream().filter(AgentToolCallResponse.class::isInstance).count());
        assertProfileAuditSafe(result.runId());
    }

    @ParameterizedTest
    @EnumSource(value = QaContextRequirement.class, names = {"NONE"})
    void plainQuestionModesReuseExistingGatewayWithoutToolModel(QaContextRequirement requirement) {
        when(plain.generateStructured(any(), eq(AgentIntentDecision.class))).thenReturn(qa(requirement));
        var result = orchestrator.execute(USER, conversation, request());
        assertCompleted(result, "普通问答结果");
        verifyNoInteractions(healthLoader);
        verify(plain).stream(any());
        assertTrue(model.prompts.isEmpty());
        assertTrue(runs.getDetail(USER, result.runId()).toolCalls().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 12})
    void emptyAndTruncatedRealQueriesReachModelWithAccurateCounts(int records) {
        jdbc.update("DELETE FROM workout_session WHERE user_id=?", USER);
        for (int i = 0; i < records; i++) session(USER, "COMPLETED", 1);
        var result = orchestrator.execute(USER, conversation, request());
        assertCompleted(result, "近期已完成" + records + "次训练");
        var data = toolData(model.prompts.getLast());
        assertEquals(records, data.get("total").intValue());
        assertEquals(Math.min(5, records), data.get("items").size());
        assertEquals(records > 5, data.get("truncated").asBoolean());
        var trace = runs.getDetail(USER, result.runId()).toolCalls().getFirst();
        assertTrue(trace.summary().contains("共 " + records + " 条，返回 " + Math.min(5, records) + " 条"));
        assertEquals(records > 5, trace.summary().contains("结果已截断"));
    }

    @Test
    void omittedParametersUseSevenDaysAndFiveItemsFromExistingQueryService() {
        model.handler = p -> Flux.just(responses(p).isEmpty() ? tool("{}") : text("默认参数查询完成"));
        var result = orchestrator.execute(USER, conversation, request());
        assertCompleted(result, "默认参数查询完成");
        var data = toolData(model.prompts.getLast());
        assertEquals(6, java.time.temporal.ChronoUnit.DAYS.between(
                LocalDate.parse(data.get("from").asString()), LocalDate.parse(data.get("to").asString())));
        assertEquals(2, data.get("total").intValue());
    }

    @Test
    void repeatingSameMessageReplaysOriginalAnswerWithoutAnotherModelOrToolLoop() {
        var request = request();
        var first = orchestrator.execute(USER, conversation, request);
        var second = orchestrator.execute(USER, conversation, request);
        assertEquals(first.runId(), second.runId());
        assertEquals(first.assistantMessageId(), second.assistantMessageId());
        assertEquals(1, count("SELECT COUNT(*) FROM agent_tool_call WHERE run_id=?", first.runId()));
        assertEquals(2, model.prompts.size());
        verify(plain).generateStructured(any(), eq(AgentIntentDecision.class));
        assertEquals(1, count("SELECT COUNT(*) FROM agent_run WHERE conversation_id=?", conversation));
        assertEquals(2, count("SELECT COUNT(*) FROM agent_message WHERE conversation_id=?", conversation));
    }

    @Test
    void toolLimitIsPersistedAsFailedRunAndTaskInsteadOfSuccessfulAssistantText() {
        var before = workoutSnapshot();
        model.handler = p -> Flux.just(tool(ARGS));
        var error = assertThrows(BusinessException.class, () -> orchestrator.execute(USER, conversation, request()));
        assertEquals("AGENT_TOOL_LIMIT_EXCEEDED", error.getCode());
        assertFailed("AGENT_TOOL_LIMIT_EXCEEDED");
        assertEquals(2, runs.getDetail(USER, onlyRun()).toolCalls().size());
        assertTrue(runs.getDetail(USER, onlyRun()).toolCalls().stream().allMatch(c -> c.status().equals("success")));
        assertEquals(3, model.prompts.size());
        assertEquals(2, responses(model.prompts.getLast()).size());
        assertEquals(before, workoutSnapshot());
    }

    @Test
    void invalidToolParameterPersistsValidationErrorAndStopsBeforeSecondModelCall() {
        model.handler = p -> Flux.just(tool("{\"lookbackDays\":31,\"limit\":5}"));
        var error = assertThrows(BusinessException.class, () -> orchestrator.execute(USER, conversation, request()));
        assertEquals("VALIDATION_ERROR", error.getCode());
        assertFailed("VALIDATION_ERROR");
        var trace = runs.getDetail(USER, onlyRun()).toolCalls();
        assertEquals(1, trace.size());
        assertEquals("failed", trace.getFirst().status());
        assertEquals("查询训练记录失败，请稍后重试", trace.getFirst().summary());
        assertEquals(1, model.prompts.size());
    }

    @Test
    void losingLeaseBetweenModelRequestAndToolExecutionCannotWriteAnswerOrFailure() {
        var before = workoutSnapshot();
        model.handler = p -> {
            jdbc.update("UPDATE agent_run_task SET lease_until=TIMESTAMPADD(SECOND,-1,UTC_TIMESTAMP(3)) WHERE run_id=?", onlyRun());
            return Flux.just(tool(ARGS));
        };
        assertThrows(AgentExecutionLostException.class, () -> orchestrator.execute(USER, conversation, request()));
        var runId = onlyRun();
        assertEquals(AgentRunStatus.RUNNING, runs.getDetail(USER, runId).status());
        assertEquals(0, count("SELECT COUNT(*) FROM agent_message WHERE run_id=? AND role='ASSISTANT'", runId));
        assertEquals(0, count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node='GENERATE_ANSWER' AND status='FAILED'", runId));
        assertEquals(1, model.prompts.size());
        assertEquals(before, workoutSnapshot());
        assertTrue(tasks.expire(runId), "existing expiry mechanism owns the terminal state after lease loss");
        assertEquals("AGENT_EXECUTION_INTERRUPTED", runs.getDetail(USER, runId).errorCode());
    }


    @Test
    void realtimeEventsSeeCommittedRowsOutsideAnyTransactionAndSafeSummaries() {
        var seen = new ArrayList<AgentToolCallResponse>();
        var result = executeWithEvents(request(), (name, data) -> {
            if (!(data instanceof AgentToolCallResponse call)) return;
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals(call.status().toUpperCase(Locale.ROOT), jdbc.queryForObject(
                    "SELECT status FROM agent_tool_call WHERE run_id=? AND tool_call_id=?", String.class, call.runId(), call.toolCallId()));
            seen.add(call);
        });
        assertCompleted(result, "近期已完成2次训练");
        assertEquals(List.of("running", "success"), seen.stream().map(AgentToolCallResponse::status).toList());
        String stored = jdbc.queryForObject("SELECT response_json FROM agent_tool_call WHERE run_id=?", String.class, result.runId());
        assertEquals(Set.of("from", "to", "queryTimezone", "sessionStatus", "total", "returnedCount", "truncated", "summary"),
                mapper.readTree(stored).properties().stream().map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet()));
        assertFalse(stored.contains("sessionId"));
        assertFalse(stored.contains("executionToken"));
    }

    @Test
    void successfulToolRemainsSuccessfulWhenLaterModelCallFails() {
        model.handler = p -> responses(p).isEmpty() ? Flux.just(tool(ARGS))
                : Flux.error(new BusinessException("AGENT_MODEL_QUOTA_EXCEEDED", "provider private error", org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE));
        assertThrows(BusinessException.class, () -> orchestrator.execute(USER, conversation, request()));
        assertEquals(AgentRunStatus.FAILED, runs.getDetail(USER, onlyRun()).status());
        assertEquals("success", runs.getDetail(USER, onlyRun()).toolCalls().getFirst().status());
    }

    @Test
    void ownedGetAndTraceMapperDoNotExposeAnotherUsersRecords() {
        var result = orchestrator.execute(USER, conversation, request());
        assertEquals(1, toolCalls.listOwned(USER, result.runId()).size());
        assertTrue(toolCalls.listOwned(OTHER, result.runId()).isEmpty());
        assertThrows(BusinessException.class, () -> runs.getDetail(OTHER, result.runId()));
        assertEquals(0, toolCallMapper.interruptRunningOwned(OTHER, result.runId()));
        assertEquals("success", toolCalls.listOwned(USER, result.runId()).getFirst().status());
    }

    @Test
    void duplicateTerminalUpdateCannotOverwriteCommittedResult() {
        var execution = claimExecution();
        var call = toolCalls.start(execution, RecentWorkoutTools.TOOL_NAME, Map.of("lookbackDays", 7));
        var finished = toolCalls.succeed(execution, call, Map.of("summary", "共 2 条"), 0);
        assertEquals(0L, finished.durationMs());
        assertThrows(IllegalStateException.class, () -> toolCalls.fail(execution, call, 10));
        assertEquals(finished, toolCalls.listOwned(USER, execution.runId()).getFirst());
    }

    @Test
    void regularRunFailureInterruptsOnlyUnfinishedCalls() {
        var execution = claimExecution();
        var success = toolCalls.start(execution, RecentWorkoutTools.TOOL_NAME, Map.of());
        toolCalls.succeed(execution, success, Map.of("summary", "完成"), 1);
        var failure = toolCalls.start(execution, RecentWorkoutTools.TOOL_NAME, Map.of());
        toolCalls.fail(execution, failure, 2);
        var interrupted = toolCalls.start(execution, RecentWorkoutTools.TOOL_NAME, Map.of());
        transactions.fail(USER, execution.runId(), "GENERATE_ANSWER", "AGENT_EXECUTION_FAILED", "合成失败", 1, execution.executionToken());
        var all = toolCalls.listOwned(USER, execution.runId());
        assertEquals(List.of("success", "failed", "failed"), all.stream().map(AgentToolCallResponse::status).toList());
        assertEquals("本次查询随任务结束而中断", all.getLast().summary());
        assertNull(all.getLast().durationMs());
        assertEquals(interrupted.toolCallId(), all.getLast().toolCallId());
    }

    @Test
    void expiredLeaseLeavesRunningTraceUntilTaskExpiryAndThenRejectsLateFinish() {
        var execution = claimExecution();
        var success = toolCalls.start(execution, RecentWorkoutTools.TOOL_NAME, Map.of());
        toolCalls.succeed(execution, success, Map.of("summary", "完成"), 1);
        var pending = toolCalls.start(execution, RecentWorkoutTools.TOOL_NAME, Map.of());
        jdbc.update("UPDATE agent_run_task SET lease_until=TIMESTAMPADD(SECOND,-1,UTC_TIMESTAMP(3)) WHERE run_id=?", execution.runId());
        assertThrows(AgentExecutionLostException.class, () -> toolCalls.succeed(execution, pending, Map.of("summary", "迟到"), 2));
        assertEquals("running", toolCalls.listOwned(USER, execution.runId()).getLast().status());
        assertTrue(tasks.expire(execution.runId()));
        var all = runs.getDetail(USER, execution.runId()).toolCalls();
        assertEquals(List.of("success", "failed"), all.stream().map(AgentToolCallResponse::status).toList());
        assertEquals("本次查询随任务结束而中断", all.getLast().summary());
        assertThrows(AgentExecutionLostException.class, () -> toolCalls.fail(execution, pending, 3));
        assertFalse(tasks.expire(execution.runId()));
        assertEquals(all, runs.getDetail(USER, execution.runId()).toolCalls());
    }

    @Test
    void terminalRunClaimCleansStrandedRunningCallsWithoutExecutingAgain() {
        var started = transactions.start(USER, conversation, request());
        var id = started.run().getId();
        jdbc.update("INSERT INTO agent_tool_call(run_id,tool_call_id,tool_name,status) VALUES (?,?,?,'RUNNING')", id, "tool-stranded", RecentWorkoutTools.TOOL_NAME);
        jdbc.update("UPDATE agent_run SET status='COMPLETED' WHERE id=?", id);
        assertNull(tasks.tryClaim(id));
        assertEquals("failed", runs.getDetail(USER, id).toolCalls().getFirst().status());
        assertEquals("SUCCEEDED", jdbc.queryForObject("SELECT state FROM agent_run_task WHERE run_id=?", String.class, id));
    }

    private AgentToolExecutionContext claimExecution() {
        var started = transactions.start(USER, conversation, request());
        var claim = tasks.tryClaim(started.run().getId());
        assertNotNull(claim);
        return AgentToolExecutionContext.from(new AgentTaskExecution(claim.run(), claim.lease(), null));
    }

    private AgentRunExecutionResponse executeWithEvents(SendMessageRequest request, AgentRunEventSink sink) {
        var started = transactions.start(USER, conversation, request);
        assertTrue(started.created());
        return runner.run(started.run().getId(), execution -> orchestrator.executeStarted(execution, sink));
    }
    private SendMessageRequest request() {
        return new SendMessageRequest("我最近七天完成了几次训练？", UUID.randomUUID().toString(),
                new SendMessageRequest.MessageContext("2099-01-01", "Asia/Shanghai"));
    }
    private AgentIntentDecision qa(QaContextRequirement requirement) { return new AgentIntentDecision(AgentIntent.FITNESS_QA, false, null, requirement); }
    private JsonNode toolData(Prompt prompt) { return mapper.readTree(responses(prompt).getLast().responseData()); }
    private void assertCompleted(AgentRunExecutionResponse result, String answer) {
        assertEquals(AgentRunStatus.COMPLETED, result.status());
        assertEquals(answer, result.content());
        assertEquals(AgentRunStatus.COMPLETED, runs.getDetail(USER, result.runId()).status());
        assertEquals("SUCCEEDED", jdbc.queryForObject("SELECT state FROM agent_run_task WHERE run_id=?", String.class, result.runId()));
        assertEquals(1, count("SELECT COUNT(*) FROM agent_message WHERE run_id=? AND role='ASSISTANT'", result.runId()));
        assertEquals(answer, jdbc.queryForObject("SELECT content FROM agent_message WHERE id=?", String.class, result.assistantMessageId()));
    }
    private void assertFailed(String code) {
        String id = onlyRun();
        assertEquals(AgentRunStatus.FAILED, runs.getDetail(USER, id).status());
        assertEquals(code, runs.getDetail(USER, id).errorCode());
        assertEquals("FAILED", jdbc.queryForObject("SELECT state FROM agent_run_task WHERE run_id=?", String.class, id));
        assertEquals(0, count("SELECT COUNT(*) FROM agent_message WHERE run_id=? AND role='ASSISTANT'", id));
        assertEquals(1, count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node='GENERATE_ANSWER' AND status='FAILED'", id));
    }
    private String onlyRun() { return jdbc.queryForObject("SELECT id FROM agent_run WHERE conversation_id=?", String.class, conversation); }
    private int count(String sql, Object... args) { return jdbc.queryForObject(sql, Integer.class, args); }
    private List<Map<String,Object>> workoutSnapshot() { return jdbc.queryForList("SELECT * FROM workout_session ORDER BY id"); }
    private void session(long user, String status, int daysAgo) {
        LocalDateTime start = LocalDate.now(ZoneOffset.UTC).minusDays(daysAgo).atTime(10,0);
        jdbc.update("INSERT INTO workout_session(user_id,status,started_at,ended_at,total_volume_kg,note) VALUES (?,?,?,?,?,?)",
                user, status, start, status.equals("COMPLETED") ? start.plusMinutes(30) : null, new BigDecimal("1200"), "synthetic-tool-acceptance");
    }
    @Test
    void profileOnlyQuestionUsesOwnedDatabaseDataAndPersistsReplayableSafeTrace() {
        when(plain.generateStructured(any(), eq(AgentIntentDecision.class))).thenReturn(qa(QaContextRequirement.USER_DATA));
        model.handler = p -> Flux.just(responses(p).isEmpty() ? tools(FitnessProfileTools.TOOL_NAME, "{}", 1)
                : text("已读取档案，每周训练目标为4天"));
        var request = request();
        var before = workoutSnapshot();
        var first = orchestrator.execute(USER, conversation, request);
        assertCompleted(first, "已读取档案，每周训练目标为4天");
        verifyNoInteractions(healthLoader);
        verify(plain, never()).stream(any());
        var data = namedToolData(model.prompts.getLast(), FitnessProfileTools.TOOL_NAME);
        assertEquals("STRENGTH", data.path("goals").get(0).asString());
        assertEquals("68.25", data.path("weightKg").asString());
        assertEquals("BODY_METRIC", data.path("weightSource").asString());
        assertNotEquals("2099-01-01", data.path("referenceDate").asString());
        for (String marker : List.of("99.99", "OTHER_PRIVATE_GOAL", "private-other-constraint", "private-medical-marker", "private-profile-note"))
            assertFalse(data.toString().contains(marker), marker);
        for (String key : List.of("userId", "executionToken", "birthDate", "medicalNotice", "note")) assertFalse(data.has(key), key);
        var trace = runs.getDetail(USER, first.runId()).toolCalls();
        assertEquals(1, trace.size()); assertEquals(FitnessProfileTools.TOOL_NAME, trace.getFirst().tool());
        assertEquals("已读取健康档案与训练目标", trace.getFirst().summary());
        assertProfileAuditSafe(first.runId());
        var replay = orchestrator.execute(USER, conversation, request);
        assertEquals(first.runId(), replay.runId()); assertEquals(first.assistantMessageId(), replay.assistantMessageId());
        assertEquals(2, model.prompts.size()); assertEquals(1, runs.getDetail(USER, first.runId()).toolCalls().size());
        assertEquals(before, workoutSnapshot());
    }

    @Test
    void missingBaseProfileRemainsSuccessfulAndReturnsOtherStoredData() {
        jdbc.update("DELETE FROM member_profile WHERE user_id=?", USER);
        when(plain.generateStructured(any(), eq(AgentIntentDecision.class))).thenReturn(qa(QaContextRequirement.USER_DATA));
        model.handler = p -> Flux.just(responses(p).isEmpty() ? tools(FitnessProfileTools.TOOL_NAME, "{}", 1) : text("基础档案尚未建立"));
        var result = orchestrator.execute(USER, conversation, request());
        assertCompleted(result, "基础档案尚未建立");
        var data = namedToolData(model.prompts.getLast(), FitnessProfileTools.TOOL_NAME);
        assertFalse(data.path("profileAvailable").asBoolean()); assertEquals("68.25", data.path("weightKg").asString());
        assertEquals(1, data.path("healthConstraints").size());
        assertEquals("已读取可用个人资料，基础档案尚未建立", runs.getDetail(USER, result.runId()).toolCalls().getFirst().summary());
        assertProfileAuditSafe(result.runId());
    }

    @Test
    void mixedToolBudgetFailurePersistsBothSuccessfulTracesButNoAssistantAnswer() {
        when(plain.generateStructured(any(), eq(AgentIntentDecision.class))).thenReturn(qa(QaContextRequirement.USER_DATA_AND_RECENT_WORKOUTS));
        model.handler = p -> Flux.just(responses(p).isEmpty() ? tools(FitnessProfileTools.TOOL_NAME, "{}", 1) : tool(ARGS));
        assertEquals("AGENT_TOOL_LIMIT_EXCEEDED", assertThrows(BusinessException.class,
                () -> orchestrator.execute(USER, conversation, request())).getCode());
        assertFailed("AGENT_TOOL_LIMIT_EXCEEDED");
        var traces = runs.getDetail(USER, onlyRun()).toolCalls();
        assertEquals(List.of(FitnessProfileTools.TOOL_NAME, RecentWorkoutTools.TOOL_NAME), traces.stream().map(AgentToolCallResponse::tool).toList());
        assertTrue(traces.stream().allMatch(c -> c.status().equals("success")));
        assertProfileAuditSafe(onlyRun());
    }

    private JsonNode namedToolData(Prompt prompt, String name) {
        return mapper.readTree(responses(prompt).stream().filter(r -> r.name().equals(name)).findFirst().orElseThrow().responseData());
    }
    private void assertProfileAuditSafe(String runId) {
        String audit = jdbc.queryForObject("SELECT CONCAT(request_json,response_json) FROM agent_tool_call WHERE run_id=? AND tool_name=?",
                String.class, runId, FitnessProfileTools.TOOL_NAME);
        for (String marker : List.of("68.25", "99.99", "STRENGTH", "private-own-constraint", "private-medical-marker", "executionToken", "birthDate"))
            assertFalse(audit.contains(marker), marker);
    }

    private HealthCoachContext health() {
        return new HealthCoachContext(USER, LocalDate.of(2099,1,1), "Asia/Shanghai", "MALE", 28,
                new BigDecimal("170"), new BigDecimal("66.6"), "BEGINNER", 3, 45, List.of("减脂"),
                List.of(), true, List.of(new HealthCoachContext.EquipmentSnapshot(2L,"哑铃",2)), List.of(1L));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = {AgentMessageMapper.class, WorkoutSessionMapper.class, ExerciseMapper.class, com.jaxon.smart_gym.profile.internal.mapper.BodyMetricMapper.class})
    @Import({AgentMessageService.class, AgentRunService.class, AgentRunTransactionService.class,
            AgentMessageRequestFingerprint.class, AgentRunOrchestrator.class, ExercisePreferencePreviewService.class, AgentConversationHistoryLoader.class, AgentHistoryWindowPolicy.class,
            AgentIntentClassifier.class, AgentIntentPromptBuilder.class, AgentPromptBuilder.class,
            AgentTaskTestConfiguration.class, AgentQaToolConfig.class, SpringAiAgentQaModelGateway.class,
            RecentWorkoutTools.class, RecentWorkoutToolExecutor.class, RecentWorkoutQueryService.class,
            FitnessProfileTools.class, FitnessProfileToolExecutor.class, FitnessProfileQueryService.class,
            com.jaxon.smart_gym.profile.internal.service.HealthProfileService.class,
            com.jaxon.smart_gym.profile.internal.service.UserEquipmentService.class,
            AgentToolExecutionService.class, WorkoutService.class, MybatisPlusConfig.class})
    static class TestConfiguration {
        @Bean DataSource dataSource() { return new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()); }
        @Bean(initMethod="migrate") Flyway flyway(DataSource source) { return Flyway.configure().dataSource(source).load(); }
        @Bean SqlSessionFactory sqlSessionFactory(DataSource source, Flyway flyway, MybatisPlusInterceptor pagination) throws Exception {
            var jdbc = new JdbcTemplate(source);
            for (long user : List.of(USER, OTHER)) jdbc.update(
                    "INSERT INTO sys_user(id,account,password_hash,display_name) VALUES (?,?,?,'合成工具验收用户')", user, "qa_tool_"+user, "unused");
            var config = new MybatisConfiguration(); config.setMapUnderscoreToCamelCase(true);
            var factory = new MybatisSqlSessionFactoryBean(); factory.setDataSource(source);
            factory.setConfiguration(config); factory.setPlugins(pagination);
            return factory.getObject();
        }
        @Bean PlatformTransactionManager transactionManager(DataSource source) { return new DataSourceTransactionManager(source); }
        @Bean JdbcTemplate jdbcTemplate(DataSource source) { return new JdbcTemplate(source); }
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
        @Bean AgentModelGateway plainGateway() { return mock(AgentModelGateway.class); }
        @Bean QaToolTestModel localModel() { return new QaToolTestModel(); }
        @Bean("agentChatClient") ChatClient chatClient(QaToolTestModel model) { return ChatClient.create(model); }
        @Bean HealthCoachContextLoader healthLoader() { return mock(HealthCoachContextLoader.class); }
        @Bean WorkoutPlanRequirementsResolver resolver() { return mock(WorkoutPlanRequirementsResolver.class); }
        @Bean WorkoutExerciseCandidateLoader candidates() { return mock(WorkoutExerciseCandidateLoader.class); }
        @Bean WorkoutPlanDraftGenerator drafts() { return mock(WorkoutPlanDraftGenerator.class); }
        @Bean WorkoutPlanDraftValidator validator() { return mock(WorkoutPlanDraftValidator.class); }
        @Bean RefreshTokenService refreshTokenService() { return mock(RefreshTokenService.class); }
    }
}
