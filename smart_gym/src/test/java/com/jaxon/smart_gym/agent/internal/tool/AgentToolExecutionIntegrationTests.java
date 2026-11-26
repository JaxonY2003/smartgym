package com.jaxon.smart_gym.agent.internal.tool;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.jaxon.smart_gym.agent.internal.entity.AgentRun;
import com.jaxon.smart_gym.agent.internal.mapper.AgentRunMapper;
import com.jaxon.smart_gym.agent.internal.mapper.AgentRunTaskMapper;
import com.jaxon.smart_gym.agent.internal.model.AgentExecutionLease;
import com.jaxon.smart_gym.agent.internal.model.AgentTaskExecution;
import com.jaxon.smart_gym.agent.internal.model.AgentToolExecutionContext;
import com.jaxon.smart_gym.agent.internal.service.AgentExecutionGuard;
import com.jaxon.smart_gym.agent.internal.service.AgentExecutionLostException;
import com.jaxon.smart_gym.agent.internal.service.AgentToolExecutionService;
import com.jaxon.smart_gym.common.config.MybatisPlusConfig;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.training.internal.mapper.ExerciseMapper;
import com.jaxon.smart_gym.workout.internal.mapper.WorkoutSessionMapper;
import com.jaxon.smart_gym.workout.internal.service.WorkoutService;

import tools.jackson.databind.json.JsonMapper;

/** Actual transaction proxies, guard SQL and workout query; no running application or external model. */
@Testcontainers
@SpringJUnitConfig(AgentToolExecutionIntegrationTests.TestConfiguration.class)
class AgentToolExecutionIntegrationTests {

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName("agent_tool_execution_test")
            .withCommand("--skip-log-bin");

    private static final String TASK_LOCK = AgentRunTaskMapper.class.getName() + ".selectForUpdate";
    private static final String RUN_LOCK = AgentRunMapper.class.getName() + ".selectOwnedForUpdate";
    private static final LocalDateTime CREATED = LocalDateTime.of(2026, 11, 20, 23, 59, 59);

    @Autowired FitnessProfileToolExecutor profileExecutor;
    @Autowired com.jaxon.smart_gym.agent.internal.context.FitnessProfileQueryService profileQueries;
    @Autowired RecentWorkoutToolExecutor executor;
    @Autowired AgentToolExecutionService gate;
    @Autowired RecentWorkoutQueryService queries;
    @Autowired AgentExecutionGuard guard;
    @Autowired AgentRunMapper runs;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource source;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ExecutionProbe probe;

    private long owner;
    private long other;
    private long ownSession;
    private AgentToolExecutionContext context;

    @BeforeEach
    void setUp() {
        owner = user();
        other = user();
        context = newContext(owner);
        ownSession = session(owner);
        session(other);
        probe.events.clear();
        probe.beforeWorkoutRead.set(null);
        probe.beforeProfileRead.set(null);
        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
    }

    @Test
    void successfulQueryUsesThreeSeparateTransactionsAndKeepsDataUnchanged() {
        assertTrue(AopUtils.isAopProxy(executor));
        assertTrue(AopUtils.isAopProxy(gate));
        assertTrue(AopUtils.isAopProxy(queries));
        assertTrue(AopUtils.isAopProxy(guard));
        var before = snapshot();

        var result = executor.query(context, null, null);

        assertEquals(List.of(ownSession), result.items().stream()
                .map(RecentWorkoutQueryService.Item::sessionId).toList());
        assertEquals(LocalDate.of(2026, 11, 20), result.to());
        assertEquals(LocalDate.of(2026, 11, 14), result.from());
        assertEquals(1L, result.total());
        var after = snapshot();
        var priorCalls = before.remove("agent_tool_call");
        var currentCalls = after.remove("agent_tool_call");
        assertEquals(before, after);
        assertEquals(priorCalls.size() + 1, currentCalls.size());
        assertEquals("SUCCESS", jdbc.queryForObject("SELECT status FROM agent_tool_call WHERE run_id=?", String.class, context.runId()));

        var locks = probe.events.stream().filter(e -> TASK_LOCK.equals(e.statement())).toList();
        var reads = workoutReads();
        assertEquals(2, locks.size());
        assertFalse(reads.isEmpty());
        Object pre = locks.get(0).holder();
        Object read = reads.getFirst().holder();
        Object post = locks.get(1).holder();
        assertNotSame(pre, read);
        assertNotSame(read, post);
        assertNotSame(pre, post);

        for (var event : probe.events) {
            assertTrue(event.active(), event.toString());
            assertNotNull(event.holder(), event.toString());
            assertNotNull(event.remainingMs(), event.toString());
            assertTrue(event.remainingMs() > 0 && event.remainingMs() <= 3000, event.toString());
            if (event.mutation()) {
                assertTrue(event.statement().startsWith("com.jaxon.smart_gym.agent.internal.mapper.AgentToolCallMapper."), event.toString());
            }
            if (isWorkout(event.statement())) {
                assertTrue(event.readOnly(), event.toString());
                assertSame(read, event.holder());
            } else {
                assertFalse(event.readOnly(), event.toString());
                assertTrue(event.holder() == pre || event.holder() == post, event.toString());
            }
        }
        assertEquals(List.of(TASK_LOCK, RUN_LOCK, TASK_LOCK, RUN_LOCK), probe.events.stream()
                .map(Event::statement).filter(s -> s.equals(TASK_LOCK) || s.equals(RUN_LOCK)).toList());
        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
        assertFalse(TransactionSynchronizationManager.hasResource(source));
    }

    @ParameterizedTest
    @ValueSource(strings = {"expired", "missing-lease", "wrong-token", "ready", "succeeded", "failed",
            "task-owner", "run-owner", "completed-run", "failed-run", "waiting-run", "missing-task",
            "forged-user", "missing-run"})
    void invalidDatabaseExecutionPreventsAnyWorkoutRead(String condition) {
        var candidate = context;
        switch (condition) {
            case "expired" -> jdbc.update("UPDATE agent_run_task SET lease_until=TIMESTAMPADD(SECOND,-1,UTC_TIMESTAMP(3)) WHERE run_id=?", context.runId());
            case "missing-lease" -> jdbc.update("UPDATE agent_run_task SET lease_until=NULL WHERE run_id=?", context.runId());
            case "wrong-token" -> jdbc.update("UPDATE agent_run_task SET execution_token=? WHERE run_id=?", UUID.randomUUID().toString(), context.runId());
            case "ready" -> taskState("READY");
            case "succeeded" -> taskState("SUCCEEDED");
            case "failed" -> taskState("FAILED");
            case "task-owner" -> jdbc.update("UPDATE agent_run_task SET user_id=? WHERE run_id=?", other, context.runId());
            case "run-owner" -> jdbc.update("UPDATE agent_run SET user_id=? WHERE id=?", other, context.runId());
            case "completed-run" -> runState("COMPLETED");
            case "failed-run" -> runState("FAILED");
            case "waiting-run" -> runState("WAITING_CONFIRMATION");
            case "missing-task" -> jdbc.update("DELETE FROM agent_run_task WHERE run_id=?", context.runId());
            case "forged-user" -> candidate = context(other, context.runId(), context.executionToken());
            case "missing-run" -> candidate = context(owner, "run-missing-" + UUID.randomUUID(), context.executionToken());
            default -> throw new AssertionError(condition);
        }
        var bound = candidate;
        var before = snapshot();

        assertThrows(AgentExecutionLostException.class, () -> executor.query(bound, 7, 5));

        assertTrue(workoutReads().isEmpty());
        assertEquals(before, snapshot());
        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
        assertFalse(TransactionSynchronizationManager.hasResource(source));
    }

    @ParameterizedTest
    @ValueSource(strings = {"replace-token", "expire-lease", "finish-run", "finish-task"})
    void leaseLossDuringARealQueryPreventsPublishingTheResult(String change) {
        String replacement = UUID.randomUUID().toString();
        probe.beforeWorkoutRead.set(() -> {
            switch (change) {
                case "replace-token" -> externalUpdate("UPDATE agent_run_task SET execution_token=? WHERE run_id=?", replacement, context.runId());
                case "expire-lease" -> externalUpdate("UPDATE agent_run_task SET lease_until=TIMESTAMPADD(SECOND,-1,UTC_TIMESTAMP(3)) WHERE run_id=?", context.runId());
                case "finish-run" -> externalUpdate("UPDATE agent_run SET status='COMPLETED' WHERE id=?", context.runId());
                case "finish-task" -> externalUpdate("UPDATE agent_run_task SET state='FAILED' WHERE run_id=?", context.runId());
                default -> throw new AssertionError(change);
            }
        });

        assertThrows(AgentExecutionLostException.class, () -> executor.query(context, 7, 5));

        assertFalse(workoutReads().isEmpty(), "The actual workout query must have run before post-check rejection");
        assertEquals(2L, probe.events.stream().filter(e -> TASK_LOCK.equals(e.statement())).count());
        var writes = probe.events.stream().filter(Event::mutation).toList();
        assertEquals(1, writes.size());
        assertEquals("com.jaxon.smart_gym.agent.internal.mapper.AgentToolCallMapper.insert", writes.getFirst().statement());
        assertEquals("RUNNING", jdbc.queryForObject("SELECT status FROM agent_tool_call WHERE run_id=?", String.class, context.runId()));
        if (change.equals("replace-token")) {
            assertEquals(replacement, jdbc.queryForObject("SELECT execution_token FROM agent_run_task WHERE run_id=?", String.class, context.runId()));
        } else if (change.equals("expire-lease")) {
            assertEquals(1, jdbc.queryForObject("SELECT lease_until <= UTC_TIMESTAMP(3) FROM agent_run_task WHERE run_id=?", Integer.class, context.runId()));
        } else if (change.equals("finish-run")) {
            assertEquals("COMPLETED", jdbc.queryForObject("SELECT status FROM agent_run WHERE id=?", String.class, context.runId()));
        } else {
            assertEquals("FAILED", jdbc.queryForObject("SELECT state FROM agent_run_task WHERE run_id=?", String.class, context.runId()));
        }
        assertFalse(TransactionSynchronizationManager.hasResource(source));
    }

    @Test
    void neverRejectsAnAmbientTransactionBeforeAnyDatabaseWork() {
        var template = new TransactionTemplate(transactions);
        template.executeWithoutResult(status -> {
            assertThrows(IllegalTransactionStateException.class, () -> executor.query(context, 7, 5));
            assertTrue(probe.events.isEmpty());
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
        });
        assertFalse(TransactionSynchronizationManager.hasResource(source));
    }

    @Test
    void requiresNewTemporarilySuspendsAnOuterReadOnlyTransaction() {
        var template = new TransactionTemplate(transactions);
        template.setReadOnly(true);
        template.executeWithoutResult(status -> {
            Object outer = TransactionSynchronizationManager.getResource(source);
            assertNotNull(outer);
            assertTrue(TransactionSynchronizationManager.isCurrentTransactionReadOnly());

            gate.verifyLease(context);

            assertSame(outer, TransactionSynchronizationManager.getResource(source));
            assertTrue(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
            assertFalse(probe.events.isEmpty());
            for (var event : probe.events) {
                assertTrue(event.active());
                assertFalse(event.readOnly());
                assertNotSame(outer, event.holder());
            }
        });
        assertFalse(TransactionSynchronizationManager.hasResource(source));
    }

    @Test
    void anEmptyHistoryIsStillASuccessAfterBothLeaseChecks() {
        jdbc.update("DELETE FROM workout_session WHERE user_id=?", owner);
        var result = executor.query(context, 7, 5);
        assertEquals(0L, result.total());
        assertTrue(result.items().isEmpty());
        assertFalse(result.truncated());
        assertEquals(2L, probe.events.stream().filter(e -> TASK_LOCK.equals(e.statement())).count());
    }

    @Test
    void invalidQueryArgumentsPreserveTheValidationErrorAndReleaseTransactions() {
        var error = assertThrows(BusinessException.class, () -> executor.query(context, 31, 5));
        assertEquals("VALIDATION_ERROR", error.getCode());
        assertEquals(2L, probe.events.stream().filter(e -> TASK_LOCK.equals(e.statement())).count());
        assertEquals("FAILED", jdbc.queryForObject("SELECT status FROM agent_tool_call WHERE run_id=?", String.class, context.runId()));
        assertTrue(workoutReads().isEmpty());
        assertFalse(TransactionSynchronizationManager.hasResource(source));
    }

    @Test
    void aRestoredExecutionReadsTheOriginalPersistedUtcCreationDay() {
        jdbc.update("UPDATE agent_run SET created_at=? WHERE id=?", Timestamp.valueOf(LocalDateTime.of(2024, 2, 29, 23, 59)), context.runId());
        var persisted = runs.selectById(context.runId());
        var restored = AgentToolExecutionContext.from(new AgentTaskExecution(persisted,
                new AgentExecutionLease(owner, context.runId(), context.executionToken()), null));
        probe.events.clear();

        var result = executor.query(restored, 1, 5);

        assertEquals(LocalDate.of(2024, 2, 29), result.from());
        assertEquals(result.from(), result.to());
        assertTrue(result.items().isEmpty(), "Current-date workout records must not move the restored reference day");
    }

    private long user() {
        String account = "tool_gate_" + UUID.randomUUID();
        jdbc.update("INSERT INTO sys_user(account,password_hash,display_name) VALUES (?,'unused','tool test')", account);
        return Objects.requireNonNull(jdbc.queryForObject("SELECT id FROM sys_user WHERE account=?", Long.class, account));
    }

    @Test
    void profileQueryUsesThreeBoundedTransactionsReadsNoWorkoutTablesAndAuditsOnlySafeSummary() {
        seedProfile(owner, "68.25"); seedProfile(other, "99.99");
        probe.events.clear(); var before = snapshot();
        assertTrue(AopUtils.isAopProxy(profileExecutor)); assertTrue(AopUtils.isAopProxy(profileQueries));
        var result = profileExecutor.query(context);
        assertEquals("68.25", result.weightKg().toPlainString()); assertEquals("BODY_METRIC", result.weightSource());
        assertEquals(List.of("STRENGTH"), result.goals()); assertEquals(1, result.healthConstraints().size());
        assertEquals("private-limit-" + owner, result.healthConstraints().getFirst().description());
        assertTrue(workoutReads().isEmpty(), "Profile tool must not query sessions or set records");
        var after = snapshot(); var priorCalls = before.remove("agent_tool_call"); var currentCalls = after.remove("agent_tool_call");
        assertEquals(before, after); assertEquals(priorCalls.size() + 1, currentCalls.size());
        var locks = probe.events.stream().filter(e -> TASK_LOCK.equals(e.statement())).toList();
        var reads = probe.events.stream().filter(e -> isProfile(e.statement())).toList();
        assertEquals(2, locks.size()); assertFalse(reads.isEmpty());
        Object pre = locks.getFirst().holder(), read = reads.getFirst().holder(), post = locks.getLast().holder();
        assertNotSame(pre, read); assertNotSame(read, post); assertNotSame(pre, post);
        for (var event : probe.events) {
            assertTrue(event.active(), event.toString()); assertNotNull(event.remainingMs(), event.toString());
            assertTrue(event.remainingMs() > 0 && event.remainingMs() <= 3000, event.toString());
            if (isProfile(event.statement())) { assertTrue(event.readOnly()); assertSame(read, event.holder()); }
            else { assertFalse(event.readOnly()); assertTrue(event.holder() == pre || event.holder() == post); }
            if (event.mutation()) assertTrue(event.statement().startsWith("com.jaxon.smart_gym.agent.internal.mapper.AgentToolCallMapper."));
        }
        assertEquals(List.of(TASK_LOCK, RUN_LOCK, TASK_LOCK, RUN_LOCK), probe.events.stream().map(Event::statement)
                .filter(id -> id.equals(TASK_LOCK) || id.equals(RUN_LOCK)).toList());
        String audit = jdbc.queryForObject("SELECT CONCAT(request_json,response_json) FROM agent_tool_call WHERE run_id=?", String.class, context.runId());
        for (String marker : List.of("68.25", "99.99", "private-limit", "private-profile-note", context.executionToken(), "STRENGTH"))
            assertFalse(audit.contains(marker), marker);
        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
        assertFalse(TransactionSynchronizationManager.hasResource(source));
    }

    @ParameterizedTest
    @ValueSource(strings = {"wrong-token", "expired", "forged-user", "completed-run", "missing-task"})
    void profileInvalidExecutionPreventsAllProfileReads(String condition) {
        var candidate = context;
        switch (condition) {
            case "wrong-token" -> candidate = context(owner, context.runId(), "forged-token");
            case "expired" -> jdbc.update("UPDATE agent_run_task SET lease_until=TIMESTAMPADD(SECOND,-1,UTC_TIMESTAMP(3)) WHERE run_id=?", context.runId());
            case "forged-user" -> candidate = context(other, context.runId(), context.executionToken());
            case "completed-run" -> runState("COMPLETED");
            case "missing-task" -> jdbc.update("DELETE FROM agent_run_task WHERE run_id=?", context.runId());
        }
        var selected = candidate;
        assertThrows(AgentExecutionLostException.class, () -> profileExecutor.query(selected));
        assertTrue(probe.events.stream().noneMatch(e -> isProfile(e.statement())));
        assertTrue(probe.events.stream().noneMatch(Event::mutation));
    }

    @ParameterizedTest
    @ValueSource(strings = {"replace-token", "expire-lease", "finish-run", "finish-task"})
    void profileLeaseLossDuringReadPreventsPublishingAndLeavesRunningTraceForCleanup(String change) {
        seedProfile(owner, "68.25"); probe.events.clear();
        probe.beforeProfileRead.set(() -> {
            switch (change) {
                case "replace-token" -> externalUpdate("UPDATE agent_run_task SET execution_token=? WHERE run_id=?", UUID.randomUUID().toString(), context.runId());
                case "expire-lease" -> externalUpdate("UPDATE agent_run_task SET lease_until=TIMESTAMPADD(SECOND,-1,UTC_TIMESTAMP(3)) WHERE run_id=?", context.runId());
                case "finish-run" -> externalUpdate("UPDATE agent_run SET status='COMPLETED' WHERE id=?", context.runId());
                case "finish-task" -> externalUpdate("UPDATE agent_run_task SET state='FAILED' WHERE run_id=?", context.runId());
            }
        });
        assertThrows(AgentExecutionLostException.class, () -> profileExecutor.query(context));
        assertTrue(probe.events.stream().anyMatch(e -> isProfile(e.statement())));
        assertEquals("RUNNING", jdbc.queryForObject("SELECT status FROM agent_tool_call WHERE run_id=?", String.class, context.runId()));
        assertEquals(1, probe.events.stream().filter(Event::mutation).count(), "Only the committed start record may be written");
        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
    }

    @Test
    void databaseProfileQueryPicksLatestNonNullWeightWithIdTieBreakerAndActiveOwnedConstraints() {
        seedProfile(owner, "67.00"); seedProfile(other, "99.99");
        jdbc.update("INSERT INTO body_metric(user_id,measured_at,weight_kg) VALUES (?,'2026-11-20 09:30:00',68.25)", owner);
        jdbc.update("INSERT INTO body_metric(user_id,measured_at,weight_kg,waist_cm) VALUES (?,'2026-11-21 09:30:00',NULL,80)", owner);
        jdbc.update("INSERT INTO health_constraint(user_id,constraint_type,description,active,started_on,ended_on) VALUES (?,'INJURY','future',1,'2026-11-21',NULL)", owner);
        jdbc.update("INSERT INTO health_constraint(user_id,constraint_type,description,active,started_on,ended_on) VALUES (?,'INJURY','expired',1,NULL,'2026-11-19')", owner);
        jdbc.update("INSERT INTO health_constraint(user_id,constraint_type,description,active) VALUES (?,'INJURY','inactive',0)", owner);
        var result = profileQueries.query(owner, LocalDate.of(2026, 11, 20));
        assertEquals("68.25", result.weightKg().toPlainString());
        assertEquals(LocalDateTime.of(2026,11,20,9,30), result.weightMeasuredAtUtc());
        assertEquals(1, result.healthConstraints().size());
        assertEquals("private-limit-" + owner, result.healthConstraints().getFirst().description());
    }

    @Test
    void realProfileQueryFailureWritesSafeFailedTraceInSeparateTransaction() {
        probe.beforeProfileRead.set(() -> { throw new IllegalStateException("private-profile-db-failure"); });
        assertThrows(RuntimeException.class, () -> profileExecutor.query(context));
        assertEquals("FAILED", jdbc.queryForObject("SELECT status FROM agent_tool_call WHERE run_id=?", String.class, context.runId()));
        assertEquals("读取健康档案失败，请稍后重试", jdbc.queryForObject("SELECT error_message FROM agent_tool_call WHERE run_id=?", String.class, context.runId()));
        String audit = jdbc.queryForObject("SELECT CONCAT(request_json,response_json,error_message) FROM agent_tool_call WHERE run_id=?", String.class, context.runId());
        assertFalse(audit.contains("private-profile-db-failure"));
        assertEquals(2, probe.events.stream().filter(Event::mutation).count());
        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
    }

    @Test
    void profileExecutorRejectsOuterTransactionBeforeAuditOrDataReads() {
        assertThrows(IllegalTransactionStateException.class, () -> new TransactionTemplate(transactions)
                .execute(status -> profileExecutor.query(context)));
        assertTrue(probe.events.isEmpty());
    }

    @Test
    void realEquipmentReadKeepsOwnedQuantityAndConfiguredStateWhileFilteringInactiveCatalog() {
        String name = "profile-equipment-" + UUID.randomUUID();
        jdbc.update("INSERT INTO equipment(name,category,status) VALUES (?,'FREE_WEIGHT','ACTIVE')", name);
        long active = jdbc.queryForObject("SELECT id FROM equipment WHERE name=?", Long.class, name);
        jdbc.update("INSERT INTO equipment(name,category,status) VALUES (?,'FREE_WEIGHT','INACTIVE')", name + "-inactive");
        long inactive = jdbc.queryForObject("SELECT id FROM equipment WHERE name=?", Long.class, name + "-inactive");
        jdbc.update("INSERT INTO user_equipment_config(user_id) VALUES (?)", owner);
        jdbc.update("INSERT INTO user_equipment(user_id,equipment_id,quantity,active) VALUES (?,?,4,1),(?,?,2,1),(?,?,99,1)",
                owner, active, owner, inactive, other, active);
        var result = profileQueries.query(owner, LocalDate.of(2026, 11, 20));
        assertTrue(result.equipmentConfigured()); assertEquals(1, result.availableEquipment().size());
        assertEquals(active, result.availableEquipment().getFirst().equipmentId());
        assertEquals(4, result.availableEquipment().getFirst().quantity());
    }

    private void seedProfile(long userId, String weight) {
        jdbc.update("INSERT INTO member_profile(user_id,gender,birth_date,height_cm,weight_kg,weekly_training_days,max_session_minutes,note) VALUES (?,'FEMALE','1998-11-23',168,70,4,45,'private-profile-note')", userId);
        jdbc.update("INSERT INTO training_goal(user_id,goal_type,status) VALUES (?,'STRENGTH','ACTIVE')", userId);
        jdbc.update("INSERT INTO body_metric(user_id,measured_at,weight_kg) VALUES (?,'2026-11-20 09:30:00',?)", userId, weight);
        jdbc.update("INSERT INTO health_constraint(user_id,constraint_type,description,active,started_on,ended_on) VALUES (?,'INJURY',?,1,'2026-11-20','2026-11-20')", userId, "private-limit-" + userId);
    }

    private static boolean isProfile(String statement) {
        return statement.startsWith("com.jaxon.smart_gym.profile.internal.mapper.");
    }

    private AgentToolExecutionContext newContext(long userId) {
        String conversation = "conv_tool_" + UUID.randomUUID();
        String run = "run_tool_" + UUID.randomUUID();
        String token = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO agent_conversation(id,user_id,title) VALUES (?,?,'tool acceptance')", conversation, userId);
        jdbc.update("INSERT INTO agent_run(id,conversation_id,user_id,status,created_at) VALUES (?,?,?,'RUNNING',?)", run, conversation, userId, Timestamp.valueOf(CREATED));
        jdbc.update("""
                INSERT INTO agent_run_task(run_id,user_id,request_json,state,execution_token,attempt_count,
                    available_at,claimed_at,heartbeat_at,lease_until,created_at,updated_at)
                VALUES (?,?,'{}','RUNNING',?,1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),
                    TIMESTAMPADD(SECOND,60,UTC_TIMESTAMP(3)),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """, run, userId, token);
        return AgentToolExecutionContext.from(new AgentTaskExecution(runs.selectById(run),
                new AgentExecutionLease(userId, run, token), null));
    }

    private AgentToolExecutionContext context(long userId, String runId, String token) {
        var run = new AgentRun();
        run.setId(runId);
        run.setUserId(userId);
        run.setCreatedAt(CREATED);
        return AgentToolExecutionContext.from(new AgentTaskExecution(run,
                new AgentExecutionLease(userId, runId, token), null));
    }

    private long session(long userId) {
        String note = "tool-session-" + UUID.randomUUID();
        jdbc.update("""
                INSERT INTO workout_session(user_id,status,started_at,ended_at,total_volume_kg,note)
                VALUES (?,'COMPLETED','2026-11-20 10:00:00','2026-11-20 10:30:00',1250.50,?)
                """, userId, note);
        return Objects.requireNonNull(jdbc.queryForObject("SELECT id FROM workout_session WHERE note=?", Long.class, note));
    }

    private void taskState(String state) {
        jdbc.update("UPDATE agent_run_task SET state=? WHERE run_id=?", state, context.runId());
    }

    private void runState(String state) {
        jdbc.update("UPDATE agent_run SET status=? WHERE id=?", state, context.runId());
    }

    /** Separate autocommit connection simulates another worker while the real query transaction is active. */
    private void externalUpdate(String sql, Object... args) {
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(sql)) {
            assertTrue(connection.getAutoCommit());
            statement.setQueryTimeout(2);
            for (int i = 0; i < args.length; i++) statement.setObject(i + 1, args[i]);
            assertEquals(1, statement.executeUpdate(), "The pre-check lock must already have been released");
        } catch (SQLException error) {
            throw new AssertionError("Concurrent worker update failed", error);
        }
    }

    private Map<String, List<Map<String, Object>>> snapshot() {
        var result = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : List.of("workout_plan", "workout_plan_day", "workout_plan_exercise",
                "workout_session", "workout_set_record", "workout_feedback", "agent_run", "agent_run_task",
                "agent_message", "agent_step", "agent_tool_call", "audit_log", "idempotency_record",
                "member_profile", "body_metric", "training_goal", "health_constraint", "user_equipment", "user_equipment_config")) {
            String key = table.equals("agent_run_task") ? "run_id" : table.equals("user_equipment_config") ? "user_id" : "id";
            result.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY " + key));
        }
        return result;
    }

    private List<Event> workoutReads() {
        return probe.events.stream().filter(e -> isWorkout(e.statement()) && !e.mutation()).toList();
    }

    private static boolean isWorkout(String statement) {
        return statement.startsWith("com.jaxon.smart_gym.workout.internal.mapper.");
    }

    record Event(String statement, boolean mutation, boolean active, boolean readOnly,
            Object holder, Long remainingMs) { }

    @Intercepts({
            @Signature(type = Executor.class, method = "query",
                    args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}),
            @Signature(type = Executor.class, method = "update",
                    args = {MappedStatement.class, Object.class})
    })
    static class ExecutionProbe implements Interceptor {
        private final DataSource source;
        final List<Event> events = new ArrayList<>();
        final AtomicReference<Runnable> beforeWorkoutRead = new AtomicReference<>();
        final AtomicReference<Runnable> beforeProfileRead = new AtomicReference<>();
        ExecutionProbe(DataSource source) { this.source = source; }

        @Override
        public Object intercept(Invocation invocation) throws Throwable {
            String statement = ((MappedStatement) invocation.getArgs()[0]).getId();
            Object holder = TransactionSynchronizationManager.getResource(source);
            Long remaining = holder instanceof ConnectionHolder connection && connection.hasTimeout()
                    ? connection.getTimeToLiveInMillis() : null;
            events.add(new Event(statement, invocation.getMethod().getName().equals("update"),
                    TransactionSynchronizationManager.isActualTransactionActive(),
                    TransactionSynchronizationManager.isCurrentTransactionReadOnly(), holder, remaining));
            if (isWorkout(statement) && invocation.getMethod().getName().equals("query")) {
                Runnable hook = beforeWorkoutRead.getAndSet(null);
                if (hook != null) hook.run();
            }
            if (isProfile(statement) && invocation.getMethod().getName().equals("query")) {
                Runnable hook = beforeProfileRead.getAndSet(null);
                if (hook != null) hook.run();
            }
            return invocation.proceed();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = {WorkoutSessionMapper.class, ExerciseMapper.class, AgentRunMapper.class, com.jaxon.smart_gym.profile.internal.mapper.BodyMetricMapper.class})
    @Import({FitnessProfileToolExecutor.class, com.jaxon.smart_gym.agent.internal.context.FitnessProfileQueryService.class,
            com.jaxon.smart_gym.profile.internal.service.HealthProfileService.class,
            com.jaxon.smart_gym.profile.internal.service.UserEquipmentService.class,
            WorkoutService.class, RecentWorkoutQueryService.class, AgentExecutionGuard.class,
            AgentToolExecutionService.class, com.jaxon.smart_gym.agent.internal.service.AgentToolCallService.class, RecentWorkoutToolExecutor.class, MybatisPlusConfig.class})
    static class TestConfiguration {
        @Bean tools.jackson.databind.json.JsonMapper toolTraceJsonMapper() { return tools.jackson.databind.json.JsonMapper.builder().build(); }
        @Bean DataSource dataSource() {
            return new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        }
        @Bean(initMethod = "migrate") Flyway flyway(DataSource source) {
            return Flyway.configure().dataSource(source).locations("classpath:db/migration").load();
        }
        @Bean ExecutionProbe executionProbe(DataSource source) { return new ExecutionProbe(source); }
        @Bean SqlSessionFactory sqlSessionFactory(DataSource source, Flyway flyway,
                MybatisPlusInterceptor pagination, ExecutionProbe probe) throws Exception {
            var config = new MybatisConfiguration();
            config.setMapUnderscoreToCamelCase(true);
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(source);
            factory.setConfiguration(config);
            factory.setPlugins(pagination, probe);
            return factory.getObject();
        }
        @Bean PlatformTransactionManager transactionManager(DataSource source) {
            return new DataSourceTransactionManager(source);
        }
        @Bean JdbcTemplate jdbcTemplate(DataSource source) { return new JdbcTemplate(source); }
        @Bean Clock clock() { return Clock.systemUTC(); }
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
    }
}
