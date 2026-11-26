package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;
import javax.sql.DataSource;

import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.annotation.MapperScan;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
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
import com.jaxon.smart_gym.agent.internal.controller.AgentController;
import com.jaxon.smart_gym.agent.internal.domain.AgentRunStatus;
import com.jaxon.smart_gym.agent.internal.dto.SendMessageRequest;
import com.jaxon.smart_gym.agent.internal.mapper.AgentRunTaskMapper;
import com.jaxon.smart_gym.agent.internal.model.AgentExecutionLease;
import com.jaxon.smart_gym.agent.internal.model.AgentHistoryWindow;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanDraft;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.exception.GlobalExceptionHandler;
import com.jaxon.smart_gym.common.trace.TraceIdUtils;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest;
import tools.jackson.databind.json.JsonMapper;

/**
 * 隔离 MySQL + 生产 Mapper/事务代理；不调用外部模型，不使用开发数据库。
 * fixture() 直接构造已持久化任务，独立验证认领后的行为，避免入队故障遮蔽全部租约测试。
 * 提交链路测试仍调用真实 start()，不会用夹具替换入队。
 */
@Testcontainers
@SpringJUnitConfig(AgentTaskReliabilityIntegrationTests.TestConfiguration.class)
class AgentTaskReliabilityIntegrationTests {
    private static final long USER = 96001L;
    private static final long OTHER = 96002L;
    @Container static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName("agent_task_reliability_test").withCommand("--skip-log-bin");
    @Autowired AgentTaskService tasks;
    @Autowired AgentTaskRunner runner;
    @Autowired AgentRunTransactionService transactions;
    @Autowired AgentExecutionGuard guard;
    @Autowired AgentRunService runs;
    @Autowired AgentMessageService messages;
    @Autowired AgentTaskSnapshotCodec snapshots;
    @Autowired AgentRunTaskMapper taskMapper;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    private String conversation;

    @BeforeEach
    void setUp() {
        jdbc.execute("DROP TRIGGER IF EXISTS fail_task_insert");
        jdbc.execute("DROP TRIGGER IF EXISTS fail_task_terminal");
        jdbc.update("DELETE FROM agent_run_task");
        jdbc.update("DELETE FROM agent_step");
        jdbc.update("DELETE FROM agent_run");
        jdbc.update("DELETE FROM agent_message");
        jdbc.update("DELETE FROM agent_conversation");
        jdbc.update("INSERT IGNORE INTO sys_user(id,account,password_hash,display_name) VALUES (?, 'task_owner','unused','任务测试用户')", USER);
        jdbc.update("INSERT IGNORE INTO sys_user(id,account,password_hash,display_name) VALUES (?, 'task_other','unused','其他用户')", OTHER);
        conversation = "conv_task_" + UUID.randomUUID();
        jdbc.update("INSERT INTO agent_conversation(id,user_id,title) VALUES (?,?,'任务可靠性验收')", conversation, USER);
    }

    @AfterEach void clearTrace() { MDC.remove(TraceIdUtils.MDC_KEY); }

    @Test
    void migrationHasUniqueRunAndBothScanIndexes() {
        assertEquals("23", jdbc.queryForObject(
                "SELECT version FROM flyway_schema_history WHERE success=1 AND version='23'", String.class));
        assertEquals(1, count("SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='agent_run_task' AND index_name='PRIMARY' AND column_name='run_id'"));
        assertEquals(2, count("SELECT COUNT(DISTINCT index_name) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='agent_run_task' AND index_name IN ('idx_agent_task_ready','idx_agent_task_expired')"));
    }

    @Test
    void submissionAndReplayHaveExactlyOneTask() {
        var request = request("same");
        var first = transactions.start(USER, conversation, request);
        var replay = transactions.start(USER, conversation, request);
        assertTrue(first.created());
        assertFalse(replay.created());
        assertEquals(first.run().getId(), replay.run().getId());
        assertEquals(1, count("SELECT COUNT(*) FROM agent_run_task"));
        assertEquals(1, count("SELECT COUNT(*) FROM agent_message"));
        assertEquals("READY", state(first.run().getId()));
        assertNull(taskMapper.selectById(first.run().getId()).getExecutionToken());
    }

    @Test
    void taskInsertFailureRollsBackMessageRunStepAndSequence() {
        jdbc.execute("CREATE TRIGGER fail_task_insert BEFORE INSERT ON agent_run_task FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='injected task insert failure'");
        var error = assertThrows(DataAccessException.class,
                () -> transactions.start(USER, conversation, request("rollback")));
        assertTrue(rootMessage(error).contains("injected task insert failure"), rootMessage(error));
        assertEquals(0, count("SELECT COUNT(*) FROM agent_message"));
        assertEquals(0, count("SELECT COUNT(*) FROM agent_run"));
        assertEquals(0, count("SELECT COUNT(*) FROM agent_step"));
        assertEquals(0, count("SELECT COUNT(*) FROM agent_run_task"));
        assertEquals(0, sequence());
    }

    @Test
    void concurrentSubmissionCreatesOneMessageRunAndTask() throws Exception {
        var results = parallel(6, ignored -> transactions.start(USER, conversation, request("race")));
        assertEquals(1, results.stream().filter(AgentRunStartResult::created).count());
        assertEquals(1, results.stream().map(r -> r.run().getId()).distinct().count());
        assertEquals(1, count("SELECT COUNT(*) FROM agent_run_task"));
        assertEquals(1, count("SELECT COUNT(*) FROM agent_message"));
        assertEquals(1, sequence());
    }

    @Test
    void readyTaskSurvivesAbsenceOfOriginalRequestThread() {
        String run = fixture("READY");
        var claim = tasks.tryClaim(run);
        assertNotNull(claim);
        assertEquals(USER, claim.lease().userId());
        assertEquals("RUNNING", state(run));
        assertEquals(1, taskMapper.selectById(run).getAttemptCount());
    }

    @Test
    void parallelClaimsHaveOneWinnerAndOneAttempt() throws Exception {
        String run = fixture("READY");
        var claims = parallel(8, ignored -> tasks.tryClaim(run));
        assertEquals(1, claims.stream().filter(java.util.Objects::nonNull).count());
        assertEquals(1, taskMapper.selectById(run).getAttemptCount());
    }

    @Test
    void concurrentRunnersExecuteBodyOnceOutsideTransaction() throws Exception {
        String run = fixture("READY");
        AtomicInteger calls = new AtomicInteger();
        parallel(6, ignored -> runner.run(run, execution -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            calls.incrementAndGet();
            return transactions.complete(USER, run, "唯一回复", execution.lease().token());
        }));
        assertEquals(1, calls.get());
        assertEquals(1, assistantCount(run));
        assertEquals("SUCCEEDED", state(run));
    }

    @ParameterizedTest
    @ValueSource(strings = {"COMPLETED", "WAITING_CONFIRMATION", "CONFIRMED", "REJECTED", "FAILED"})
    void readyTaskForFinishedRunIsAlignedWithoutExecuting(String finalStatus) {
        String run = fixture("READY");
        jdbc.update("UPDATE agent_run SET status=? WHERE id=?", finalStatus, run);
        assertNull(tasks.tryClaim(run));
        assertEquals(finalStatus.equals("FAILED") ? "FAILED" : "SUCCEEDED", state(run));
        assertEquals(finalStatus, runStatus(run));
    }

    @Test
    void readyScanUsesAvailableAtAndImmediateClaimIgnoresGracePeriod() {
        String run = fixture("READY");
        jdbc.update("UPDATE agent_run_task SET available_at=TIMESTAMPADD(DAY,1,UTC_TIMESTAMP(3)) WHERE run_id=?", run);
        assertTrue(tasks.ready(16).isEmpty());
        assertNotNull(tasks.tryClaim(run));
    }

    @Test
    void heartbeatRenewsOldRunUsingLeaseNotCreationTime() {
        String run = fixture("RUNNING");
        jdbc.update("UPDATE agent_run_task SET created_at=TIMESTAMPADD(HOUR,-2,UTC_TIMESTAMP(3)),lease_until=TIMESTAMPADD(SECOND,20,UTC_TIMESTAMP(3)) WHERE run_id=?", run);
        var before = taskMapper.selectById(run).getLeaseUntil();
        assertTrue(tasks.heartbeat(lease(run)));
        assertTrue(taskMapper.selectById(run).getLeaseUntil().isAfter(before));
        assertFalse(tasks.expired(32).contains(run));
    }

    @Test
    void wrongUserAndTokenCannotRenewOrWrite() {
        String run = fixture("RUNNING");
        assertFalse(tasks.heartbeat(new AgentExecutionLease(OTHER, run, token())));
        assertFalse(tasks.heartbeat(new AgentExecutionLease(USER, run, "wrong-token")));
        assertThrows(AgentExecutionLostException.class, () -> transactions.complete(OTHER, run, "越权", token()));
        assertThrows(AgentExecutionLostException.class, () -> transactions.complete(USER, run, "旧执行者", "wrong-token"));
        assertEquals(0, assistantCount(run));
        assertEquals("RUNNING", runStatus(run));
    }

    @ParameterizedTest
    @ValueSource(strings = {"context", "intent", "node", "reply", "complete", "draft", "fail"})
    void everyExecutionWriteRejectsReplacedToken(String operation) {
        String run = fixture("RUNNING");
        jdbc.update("UPDATE agent_run_task SET execution_token=? WHERE run_id=?", UUID.randomUUID().toString(), run);
        assertThrows(AgentExecutionLostException.class, () -> {
            switch (operation) {
                case "context" -> transactions.contextLoaded(USER, run, AgentHistoryWindow.empty(), 0, token());
                case "intent" -> transactions.intentDetected(USER, run, null, 0, token());
                case "node" -> transactions.nodeSucceeded(USER, run, "NODE", null, 0, token());
                case "reply" -> transactions.replyPrepared(USER, run, "ANSWER", "问题", "回答", 0, token());
                case "complete" -> transactions.complete(USER, run, "回答", token());
                case "draft" -> transactions.draftPrepared(USER, run, draft(), token());
                case "fail" -> transactions.fail(USER, run, "FAIL", "ERROR", "失败", 0, token());
                default -> throw new AssertionError(operation);
            }
        });
        assertUnfinished(run);
        assertEquals(0, assistantCount(run));
    }

    @Test
    void heartbeatContinuesWhileOnlyExecutionThreadIsBusy() throws Exception {
        String run = fixture("READY");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var completed = new CompletableFuture<Void>();
        var executor = executor();
        try {
            executor.execute(() -> {
                try {
                    runner.run(run, execution -> {
                        // 保持模型占用唯一执行线程，心跳仍应由独立 timer 续租。
                        jdbc.update("UPDATE agent_run_task SET lease_until=TIMESTAMPADD(SECOND,25,UTC_TIMESTAMP(3)) WHERE run_id=?", run);
                        entered.countDown();
                        awaitLong(release);
                        return transactions.complete(USER, run, "耗时任务回复", execution.lease().token());
                    });
                    completed.complete(null);
                } catch (Throwable error) {
                    entered.countDown();
                    completed.completeExceptionally(error);
                }
            });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            if (completed.isCompletedExceptionally()) completed.get(1, TimeUnit.SECONDS);
            var before = taskMapper.selectById(run).getLeaseUntil();
            waitFor(() -> taskMapper.selectById(run).getLeaseUntil().isAfter(before), 15000);
            assertEquals(1, executor.getActiveCount());
            release.countDown();
            completed.get(5, TimeUnit.SECONDS);
            assertEquals("SUCCEEDED", state(run));
        } finally { release.countDown(); executor.shutdown(); }
    }

    @Test
    void expiredTokenCannotResurrectOrWriteBeforeReaperRuns() {
        String run = fixture("RUNNING");
        expireLease(run);
        assertFalse(tasks.heartbeat(lease(run)));
        assertThrows(AgentExecutionLostException.class, () -> transactions.complete(USER, run, "过期结果", token()));
        assertThrows(AgentExecutionLostException.class, () -> transactions.draftPrepared(USER, run, draft(), token()));
        assertThrows(AgentExecutionLostException.class, () -> transactions.fail(USER, run, "LATE", "LATE", "过期失败", 0, token()));
        assertEquals("RUNNING", runStatus(run));
        assertEquals(0, assistantCount(run));
    }

    @Test
    void expiredTaskFailsExactlyOnceWithoutNewModelAttempt() {
        String run = fixture("RUNNING");
        expireLease(run);
        assertTrue(tasks.expired(32).contains(run));
        assertTrue(tasks.expire(run));
        assertFalse(tasks.expire(run));
        assertEquals("FAILED", state(run));
        assertEquals("FAILED", runStatus(run));
        assertEquals("AGENT_EXECUTION_INTERRUPTED", runs.getDetail(USER, run).errorCode());
        assertNotNull(taskMapper.selectById(run).getCompletedAt());
        assertEquals(1, count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node='EXECUTION_INTERRUPTED'", run));
        assertEquals(1, taskMapper.selectById(run).getAttemptCount());
    }

    @Test
    void staleScanDoesNotExpireRenewedTask() {
        String run = fixture("RUNNING");
        expireLease(run);
        assertTrue(tasks.expired(32).contains(run));
        jdbc.update("UPDATE agent_run_task SET lease_until=TIMESTAMPADD(SECOND,60,UTC_TIMESTAMP(3)) WHERE run_id=?", run);
        assertFalse(tasks.expire(run));
        assertEquals("RUNNING", runStatus(run));
    }

    @Test
    void staleWorkerCannotCompleteOrSaveDraftAfterExpiration() {
        String run = fixture("RUNNING");
        expireLease(run);
        tasks.expire(run);
        assertThrows(AgentExecutionLostException.class, () -> transactions.complete(USER, run, "晚到回复", token()));
        assertThrows(AgentExecutionLostException.class, () -> transactions.draftPrepared(USER, run, draft(), token()));
        assertEquals(0, assistantCount(run));
        assertNull(runs.getDetail(USER, run).draft());
        assertEquals("FAILED", state(run));
    }

    @ParameterizedTest
    @ValueSource(strings = {"COMPLETED", "WAITING_CONFIRMATION", "CONFIRMED", "REJECTED", "FAILED"})
    void expiredTaskNeverOverwritesExistingFinalRun(String finalStatus) {
        String run = fixture("RUNNING");
        jdbc.update("UPDATE agent_run SET status=?,error_code='original-error' WHERE id=?", finalStatus, run);
        expireLease(run);
        assertTrue(tasks.expire(run));
        assertEquals(finalStatus, runStatus(run));
        assertEquals("original-error", runs.getDetail(USER, run).errorCode());
        assertEquals(finalStatus.equals("FAILED") ? "FAILED" : "SUCCEEDED", state(run));
        assertEquals(0, count("SELECT COUNT(*) FROM agent_step WHERE run_id=?", run));
    }

    @Test
    void completedAnswerAndTaskCommitTogether() {
        String run = fixture("RUNNING");
        var result = transactions.complete(USER, run, "测试回复", token());
        assertEquals(AgentRunStatus.COMPLETED, result.status());
        assertEquals("SUCCEEDED", state(run));
        assertEquals(1, assistantCount(run));
        assertNull(taskMapper.selectById(run).getLeaseUntil());
        assertNotNull(taskMapper.selectById(run).getCompletedAt());
    }

    @Test
    void savedDraftEndsExecutionTaskWhileRunWaitsForConfirmation() {
        String run = fixture("RUNNING");
        var result = transactions.draftPrepared(USER, run, draft(), token());
        assertEquals(AgentRunStatus.WAITING_CONFIRMATION, result.status());
        assertNull(result.detail().completedAt());
        assertNotNull(result.detail().draft());
        assertEquals("SUCCEEDED", state(run), "等待用户确认时，执行任务必须已结束");
        assertNotNull(taskMapper.selectById(run).getCompletedAt());
        assertNull(taskMapper.selectById(run).getLeaseUntil());
    }

    @Test
    void failureAndTaskCommitTogether() {
        String run = fixture("RUNNING");
        transactions.fail(USER, run, "MODEL", "MODEL_UNAVAILABLE", "模拟模型不可用", 10, token());
        assertEquals("FAILED", state(run));
        assertEquals("FAILED", runStatus(run));
        assertEquals("MODEL_UNAVAILABLE", runs.getDetail(USER, run).errorCode());
        assertEquals(1, count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND status='FAILED'", run));
    }

    @Test
    void taskFinishFailureRollsBackAnswerRunStepsAndSequence() {
        String run = fixture("RUNNING");
        injectTerminalFailure();
        assertThrows(DataAccessException.class, () -> transactions.complete(USER, run, "不能部分提交", token()));
        assertUnfinished(run);
        assertEquals(0, assistantCount(run));
        assertEquals(0, sequence());
    }

    @Test
    void taskFinishFailureRollsBackRunFailureAndStep() {
        String run = fixture("RUNNING");
        injectTerminalFailure();
        assertThrows(DataAccessException.class, () -> transactions.fail(USER, run, "MODEL", "MODEL_UNAVAILABLE", "错误", 0, token()));
        assertUnfinished(run);
        assertNull(runs.getDetail(USER, run).errorCode());
    }

    @Test
    void taskFinishFailureRollsBackDraftToo() {
        String run = fixture("RUNNING");
        injectTerminalFailure();
        assertThrows(DataAccessException.class, () -> transactions.draftPrepared(USER, run, draft(), token()));
        assertUnfinished(run);
        assertNull(runs.getDetail(USER, run).draft());
        assertEquals(0, assistantCount(run));
        assertEquals(0, sequence());
    }

    @Test
    void expirationRollsBackRunAndStepIfTaskFinishFails() {
        String run = fixture("RUNNING");
        expireLease(run);
        injectTerminalFailure();
        assertThrows(DataAccessException.class, () -> tasks.expire(run));
        assertUnfinished(run);
    }

    @Test
    void duplicateTerminalWriteIsFenced() {
        String run = fixture("RUNNING");
        transactions.complete(USER, run, "第一次", token());
        assertThrows(AgentExecutionLostException.class, () -> transactions.complete(USER, run, "第二次", token()));
        assertEquals(1, assistantCount(run));
        assertEquals("COMPLETED", runStatus(run));
    }

    @Test
    void invalidSnapshotFailsTaskWithoutExecutingBody() {
        String run = fixture("READY");
        jdbc.update("UPDATE agent_run_task SET request_json='{}' WHERE run_id=?", run);
        AtomicInteger calls = new AtomicInteger();
        var error = assertThrows(BusinessException.class, () -> runner.run(run, execution -> {
            calls.incrementAndGet();
            return null;
        }));
        assertEquals("AGENT_TASK_PAYLOAD_INVALID", error.getCode());
        assertEquals(0, calls.get());
        assertEquals("FAILED", state(run));
        assertEquals("AGENT_TASK_PAYLOAD_INVALID", runs.getDetail(USER, run).errorCode());
    }

    @Test
    void driverExceptionPersistsFailureAndRestoresCallingTrace() {
        String run = fixture("READY");
        MDC.put(TraceIdUtils.MDC_KEY, "caller-trace");
        assertThrows(IllegalStateException.class, () -> runner.run(run, execution -> {
            assertEquals("task-trace", MDC.get(TraceIdUtils.MDC_KEY));
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            throw new IllegalStateException("模拟执行驱动异常");
        }));
        assertEquals("caller-trace", MDC.get(TraceIdUtils.MDC_KEY));
        assertEquals("FAILED", state(run));
        assertEquals("AGENT_EXECUTION_FAILED", runs.getDetail(USER, run).errorCode());
    }

    @Test
    void threadPoolRejectionLeavesTaskReadyWithoutClaiming() throws Exception {
        String run = fixture("READY");
        var release = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        var worker = mock(AgentTaskWorker.class);
        var executor = executor();
        try {
            executor.execute(() -> { started.countDown(); await(release); });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            var dispatcher = new AgentTaskDispatcher(tasks, worker, executor);
            assertFalse(dispatcher.submit(USER, run, AgentRunEventSink.NOOP, () -> {}));
            var task = taskMapper.selectById(run);
            assertEquals("READY", task.getState());
            assertNull(task.getExecutionToken());
            assertEquals(0, task.getAttemptCount());
            verifyNoInteractions(worker);
        } finally { release.countDown(); executor.shutdown(); }
    }

    @Test
    void repeatedScansRecoverReadyTaskOnce() throws Exception {
        String run = fixture("READY");
        var orchestrator = mock(AgentRunOrchestrator.class);
        when(orchestrator.executeStarted(any(), any())).thenAnswer(call -> {
            var execution = call.<com.jaxon.smart_gym.agent.internal.model.AgentTaskExecution>getArgument(0);
            return transactions.complete(USER, run, "扫描器回复", execution.lease().token());
        });
        var executor = executor();
        try {
            var dispatcher = new AgentTaskDispatcher(tasks, new AgentTaskWorker(runner, orchestrator, runs), executor);
            dispatcher.dispatchReady();
            waitFor(() -> "SUCCEEDED".equals(state(run)), 5000);
            dispatcher.dispatchReady();
            verify(orchestrator, times(1)).executeStarted(any(), any());
            assertEquals(1, assistantCount(run));
            assertEquals(1, taskMapper.selectById(run).getAttemptCount());
        } finally { executor.shutdown(); }
    }

    @Test
    void lostExecutionScanUsesSameAtomicExpirationPath() {
        String run = fixture("RUNNING");
        expireLease(run);
        var executor = executor();
        try {
            var worker = mock(AgentTaskWorker.class);
            var dispatcher = new AgentTaskDispatcher(tasks, worker, executor);
            dispatcher.expireLostExecutions();
            dispatcher.expireLostExecutions();
            assertEquals("FAILED", state(run));
            assertEquals(1, count("SELECT COUNT(*) FROM agent_step WHERE run_id=?", run));
            verifyNoInteractions(worker);
        } finally { executor.shutdown(); }
    }

    @Test
    void disconnectDoesNotCancelPersistedTaskOrAnswer() throws IOException {
        String run = fixture("RUNNING");
        var emitter = mock(SseEmitter.class);
        doThrow(new IOException("模拟断线")).when(emitter).send(any(SseEmitter.SseEventBuilder.class));
        var sink = new AgentStreamService.SseEventSink(emitter, run);
        sink.send("token", new AgentRunEventSink.Token(run, "片段"));
        transactions.complete(USER, run, "完整回复", token());
        sink.send("done", "ignored");
        assertEquals("SUCCEEDED", state(run));
        assertEquals("COMPLETED", runStatus(run));
        assertEquals(1, assistantCount(run));
        verify(emitter, times(1)).send(any(SseEmitter.SseEventBuilder.class));
    }

    @Test
    void failedRunIsRecoverableThroughOwnedHttpGet() throws Exception {
        String run = fixture("RUNNING");
        expireLease(run);
        tasks.expire(run);
        var controller = new AgentController(mock(AgentConversationService.class), messages, runs,
                new AgentStreamService(transactions, mock(AgentTaskDispatcher.class)));
        var jwt = Jwt.withTokenValue("local-test").header("alg", "none").subject(Long.toString(USER)).build();
        var resolver = new org.springframework.web.method.support.HandlerMethodArgumentResolver() {
            public boolean supportsParameter(org.springframework.core.MethodParameter p) { return p.getParameterType() == Jwt.class; }
            public Object resolveArgument(org.springframework.core.MethodParameter p,
                    org.springframework.web.method.support.ModelAndViewContainer c,
                    org.springframework.web.context.request.NativeWebRequest r,
                    org.springframework.web.bind.support.WebDataBinderFactory f) { return jwt; }
        };
        MockMvcBuilders.standaloneSetup(controller).setCustomArgumentResolvers(resolver)
                .setControllerAdvice(new GlobalExceptionHandler()).build()
                .perform(get("/api/v1/agent/runs/" + run)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("FAILED"))
                .andExpect(jsonPath("$.data.errorCode").value("AGENT_EXECUTION_INTERRUPTED"));
        var error = assertThrows(BusinessException.class, () -> runs.getDetail(OTHER, run));
        assertEquals(404, error.getStatus().value());
    }

    @Test
    void executionGuardRequiresExistingWritableTransaction() {
        String run = fixture("RUNNING");
        assertThrows(org.springframework.transaction.IllegalTransactionStateException.class,
                () -> guard.lock(USER, run, token()));
        var readOnly = new TransactionTemplate(transactionManager);
        readOnly.setReadOnly(true);
        assertThrows(IllegalStateException.class, () -> readOnly.executeWithoutResult(s -> guard.lock(USER, run, token())));
    }

    private String fixture(String state) {
        String run = "run_task_" + UUID.randomUUID();
        jdbc.update("INSERT INTO agent_run(id,conversation_id,user_id) VALUES (?,?,?)", run, conversation, USER);
        String snapshot = snapshots.encode(request("fixture-" + UUID.randomUUID()));
        jdbc.update("""
                INSERT INTO agent_run_task(run_id,user_id,request_json,trace_id,state,execution_token,
                    attempt_count,available_at,claimed_at,heartbeat_at,lease_until,created_at,updated_at)
                VALUES (?,?,?,'task-trace',?,?,?,TIMESTAMPADD(SECOND,-3,UTC_TIMESTAMP(3)),
                    UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),TIMESTAMPADD(SECOND,60,UTC_TIMESTAMP(3)),
                    UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """, run, USER, snapshot, state, state.equals("RUNNING") ? token() : null,
                state.equals("RUNNING") ? 1 : 0);
        return run;
    }

    private SendMessageRequest request(String key) { return new SendMessageRequest("测试训练问题", key, null); }
    private String token() { return "12345678-1234-1234-1234-123456789abc"; }
    private AgentExecutionLease lease(String run) { return new AgentExecutionLease(USER, run, token()); }
    private void expireLease(String run) { jdbc.update("UPDATE agent_run_task SET lease_until=TIMESTAMPADD(SECOND,-1,UTC_TIMESTAMP(3)) WHERE run_id=?", run); }
    private String state(String run) { return jdbc.queryForObject("SELECT state FROM agent_run_task WHERE run_id=?", String.class, run); }
    private String runStatus(String run) { return jdbc.queryForObject("SELECT status FROM agent_run WHERE id=?", String.class, run); }
    private int assistantCount(String run) { return count("SELECT COUNT(*) FROM agent_message WHERE run_id=? AND role='ASSISTANT'", run); }
    private int sequence() { return count("SELECT last_message_sequence FROM agent_conversation WHERE id=?", conversation); }
    private int count(String sql, Object... args) { return jdbc.queryForObject(sql, Integer.class, args); }
    private void assertUnfinished(String run) {
        assertEquals("RUNNING", state(run));
        assertEquals("RUNNING", runStatus(run));
        assertEquals(0, count("SELECT COUNT(*) FROM agent_step WHERE run_id=?", run));
    }
    private void injectTerminalFailure() {
        jdbc.execute("""
                CREATE TRIGGER fail_task_terminal BEFORE UPDATE ON agent_run_task FOR EACH ROW
                BEGIN
                  IF NEW.state IN ('SUCCEEDED','FAILED') AND OLD.state='RUNNING' THEN
                    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='injected task finish failure';
                  END IF;
                END
                """);
    }
    private ThreadPoolTaskExecutor executor() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(0);
        executor.setThreadNamePrefix("agent-task-acceptance-");
        executor.initialize();
        return executor;
    }
    private static void awaitLong(CountDownLatch latch) {
        try { if (!latch.await(25, TimeUnit.SECONDS)) throw new IllegalStateException("模型等待超时"); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
    }
    private static void await(CountDownLatch latch) {
        try { if (!latch.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("等待超时"); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
    }
    private static void waitFor(java.util.function.BooleanSupplier condition, long millis) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(25);
        }
        assertTrue(condition.getAsBoolean(), "后台任务未在期限内结束");
    }
    private String rootMessage(Throwable error) {
        while (error.getCause() != null) error = error.getCause();
        return error.getMessage();
    }
    private <T> List<T> parallel(int size, IntFunction<T> body) throws Exception {
        var ready = new CountDownLatch(size);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(size)) {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < size; i++) {
                int index = i;
                futures.add(pool.submit(() -> { ready.countDown(); await(start); return body.apply(index); }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            List<T> result = new ArrayList<>();
            for (var future : futures) result.add(future.get(20, TimeUnit.SECONDS));
            return result;
        }
    }
    private WorkoutPlanDraft draft() {
        var exercise = new WorkoutPlanCreateRequest.WorkoutPlanExerciseRequest(1L, 3, 8, 12, null, 60, null, null);
        var day = new WorkoutPlanCreateRequest.WorkoutPlanDayRequest(1, "训练日", 30, null, List.of(exercise));
        var plan = new WorkoutPlanCreateRequest("租约草稿测试", "MUSCLE_GAIN", LocalDate.of(2026,11,23),
                LocalDate.of(2026,11,29), 1, 1, List.of(day));
        return new WorkoutPlanDraft(plan, List.of(), List.of());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = AgentRunTaskMapper.class)
    @Import({AgentMessageService.class, AgentRunService.class, AgentRunTransactionService.class,
            AgentMessageRequestFingerprint.class, AgentTaskTestConfiguration.class})
    static class TestConfiguration {
        @Bean DataSource dataSource() { return new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()); }
        @Bean(initMethod = "migrate") Flyway flyway(DataSource source) { return Flyway.configure().dataSource(source).load(); }
        @Bean SqlSessionFactory sqlSessionFactory(DataSource source, Flyway flyway) throws Exception {
            var config = new MybatisConfiguration();
            config.setMapUnderscoreToCamelCase(true);
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(source);
            factory.setConfiguration(config);
            return factory.getObject();
        }
        @Bean PlatformTransactionManager transactionManager(DataSource source) { return new DataSourceTransactionManager(source); }
        @Bean JdbcTemplate jdbcTemplate(DataSource source) { return new JdbcTemplate(source); }
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
    }
}
