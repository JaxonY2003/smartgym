package com.jaxon.smart_gym.agent.internal.tool;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.jaxon.smart_gym.common.config.MybatisPlusConfig;
import com.jaxon.smart_gym.training.internal.mapper.ExerciseMapper;
import com.jaxon.smart_gym.workout.internal.mapper.WorkoutSessionMapper;
import com.jaxon.smart_gym.workout.internal.service.WorkoutService;

import tools.jackson.databind.json.JsonMapper;

/** Real business services, transaction proxies, pagination and isolated MySQL; no model or application config. */
@Testcontainers
@SpringJUnitConfig(RecentWorkoutQueryIntegrationTests.TestConfiguration.class)
class RecentWorkoutQueryIntegrationTests {

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName("recent_workout_query_test")
            .withCommand("--skip-log-bin");

    private static final LocalDate REFERENCE = LocalDate.of(2026, 11, 20);

    @Autowired RecentWorkoutQueryService queries;
    @Autowired WorkoutService workouts;
    @Autowired JdbcTemplate jdbc;
    @Autowired QueryTransactionProbe probe;
    @Autowired JsonMapper jsonMapper;

    private long owner;
    private long other;

    @BeforeEach
    void setUp() {
        owner = newUser();
        other = newUser();
        probe.reads.clear();
        probe.writes.clear();
    }

    @Test
    void filtersByTrustedUserAndCompletedStatusInTheRealQuery() {
        long mine = session(owner, "COMPLETED", "2026-11-19T10:00:00");
        long theirs = session(other, "COMPLETED", "2026-11-20T12:00:00");
        session(owner, "IN_PROGRESS", "2026-11-20T13:00:00");
        session(owner, "CANCELLED", "2026-11-20T14:00:00");
        session(owner, "COMPLETED", null);

        var result = queries.query(owner, REFERENCE, 7, 10);
        var otherResult = queries.query(other, REFERENCE, 7, 10);

        assertEquals(List.of(mine), ids(result));
        assertEquals(1L, result.total());
        assertEquals(List.of(theirs), ids(otherResult));
        assertEquals(1L, otherResult.total());
    }

    @Test
    void includesBothUtcBoundaryDaysAndExcludesTheNextMidnight() {
        session(owner, "COMPLETED", "2026-11-13T23:59:59.999");
        long start = session(owner, "COMPLETED", "2026-11-14T00:00:00");
        long end = session(owner, "COMPLETED", "2026-11-20T23:59:59.999");
        session(owner, "COMPLETED", "2026-11-21T00:00:00");

        var result = queries.query(owner, REFERENCE, 7, 10);

        assertEquals(List.of(end, start), ids(result));
        assertEquals(2L, result.total());
        assertEquals("UTC", result.queryTimezone());
        assertEquals(ZoneOffset.UTC, result.items().getFirst().startedAt().getOffset());
    }

    @Test
    void paginationKeepsTheExactTotalAndUsesIdAsTheTimestampTieBreaker() {
        List<Long> inserted = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            inserted.add(session(owner, "COMPLETED", "2026-11-19T10:00:00"));
        }

        var result = queries.query(owner, REFERENCE, 7, 3);

        assertEquals(List.of(inserted.get(6), inserted.get(5), inserted.get(4)), ids(result));
        assertEquals(7L, result.total());
        assertEquals(3, result.returnedCount());
        assertTrue(result.truncated());
    }

    @Test
    void aOneDayWindowDoesNotIncludeEitherAdjacentDay() {
        session(owner, "COMPLETED", "2026-11-19T23:59:59.999");
        long today = session(owner, "COMPLETED", "2026-11-20T00:00:00");
        session(owner, "COMPLETED", "2026-11-21T00:00:00");

        var result = queries.query(owner, REFERENCE, 1, 1);

        assertEquals(List.of(today), ids(result));
        assertEquals(REFERENCE, result.from());
        assertEquals(1L, result.total());
        assertFalse(result.truncated());
    }

    @Test
    void maximumWindowAndLimitAreAppliedByRealPagination() {
        session(owner, "COMPLETED", "2026-10-21T23:59:59.999");
        session(owner, "COMPLETED", "2026-10-22T00:00:00");
        for (int i = 1; i < 12; i++) {
            session(owner, "COMPLETED", "2026-11-19T10:00:00");
        }

        var result = queries.query(owner, REFERENCE, 30, 10);

        assertEquals(LocalDate.of(2026, 10, 22), result.from());
        assertEquals(12L, result.total());
        assertEquals(10, result.items().size());
        assertTrue(result.truncated());
    }

    @Test
    void preservesMissingEndTimeAndZeroMetricsFromTheDatabase() {
        long unfinishedData = session(owner, "COMPLETED", "2026-11-20T10:00:00");
        jdbc.update("UPDATE workout_session SET ended_at = NULL, total_volume_kg = 0 WHERE id = ?",
                unfinishedData);
        long zeroDuration = session(owner, "COMPLETED", "2026-11-19T10:00:00");
        jdbc.update("UPDATE workout_session SET ended_at = started_at WHERE id = ?", zeroDuration);

        var result = queries.query(owner, REFERENCE, 7, 5);

        assertNull(result.items().getFirst().durationMinutes());
        assertEquals(0, BigDecimal.ZERO.compareTo(result.items().getFirst().totalVolumeKg()));
        assertEquals(0L, result.items().get(1).durationMinutes());
    }

    @Test
    void noMatchesReturnsAnEmptyNonTruncatedResultEvenIfOtherUsersHaveData() {
        session(other, "COMPLETED", "2026-11-20T10:00:00");
        session(owner, "COMPLETED", "2026-10-01T10:00:00");

        var result = queries.query(owner, REFERENCE, null, null);

        assertEquals(0L, result.total());
        assertEquals(0, result.returnedCount());
        assertTrue(result.items().isEmpty());
        assertFalse(result.truncated());
    }

    @Test
    void realServicesRunInAShortReadOnlyTransactionAndReleaseIt() {
        session(owner, "COMPLETED", "2026-11-19T10:00:00");
        assertTrue(AopUtils.isAopProxy(queries));
        assertTrue(AopUtils.isAopProxy(workouts));
        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());

        queries.query(owner, REFERENCE, 7, 5);

        assertFalse(probe.reads.isEmpty(), "The probe must observe actual MyBatis queries");
        for (var read : probe.reads) {
            assertTrue(read.active(), read.toString());
            assertTrue(read.readOnly(), read.toString());
            assertNotNull(read.remainingMs(), read.toString());
            assertTrue(read.remainingMs() > 0 && read.remainingMs() <= 3000, read.toString());
        }
        assertTrue(probe.writes.isEmpty(), probe.writes.toString());
        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
        assertFalse(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
    }

    @Test
    void queryingDoesNotChangeTrainingPlansSessionsOrAgentState() {
        session(owner, "COMPLETED", "2026-11-19T10:00:00");
        var before = businessSnapshot();

        queries.query(owner, REFERENCE, 7, 5);

        assertEquals(before, businessSnapshot());
        assertTrue(probe.writes.isEmpty(), probe.writes.toString());
    }

    @Test
    void databaseFeedbackAndFreeTextDoNotReachTheSerializedSummary() {
        long id = session(owner, "COMPLETED", "2026-11-19T10:00:00");
        jdbc.update("""
                INSERT INTO workout_feedback (session_id, user_id, feeling, pain_body_part, pain_level)
                VALUES (?, ?, 'private-feedback-marker', 'KNEE', 3)
                """, id, owner);

        var result = queries.query(owner, REFERENCE, 7, 5);
        String json = jsonMapper.writeValueAsString(result);

        assertEquals(List.of(id), ids(result));
        for (String excluded : List.of("private-session-marker", "private-feedback-marker",
                "KNEE", "painBodyPart", "painLevel", "fatigueLevel", "note", "sets", "feedback", "userId")) {
            assertFalse(json.contains(excluded), json);
        }
        assertEquals(30L, result.items().getFirst().durationMinutes());
        assertEquals(new BigDecimal("1200.50"), result.items().getFirst().totalVolumeKg());
    }

    private long newUser() {
        String account = "recent_workout_" + UUID.randomUUID();
        jdbc.update("INSERT INTO sys_user (account, password_hash, display_name) VALUES (?, 'unused', 'test')",
                account);
        return Objects.requireNonNull(jdbc.queryForObject(
                "SELECT id FROM sys_user WHERE account = ?", Long.class, account));
    }

    private long session(long user, String status, String started) {
        LocalDateTime time = started == null ? null : LocalDateTime.parse(started);
        String marker = "private-session-marker-" + UUID.randomUUID();
        jdbc.update("""
                INSERT INTO workout_session (user_id, status, started_at, ended_at, total_volume_kg,
                    pain_body_part, pain_level, note)
                VALUES (?, ?, ?, ?, 1200.50, 'KNEE', 2, ?)
                """, user, status, time == null ? null : Timestamp.valueOf(time),
                time == null ? null : Timestamp.valueOf(time.plusMinutes(30)), marker);
        return Objects.requireNonNull(jdbc.queryForObject(
                "SELECT id FROM workout_session WHERE user_id = ? AND note = ?", Long.class, user, marker));
    }

    private List<Long> ids(RecentWorkoutQueryService.Result result) {
        return result.items().stream().map(RecentWorkoutQueryService.Item::sessionId).toList();
    }

    private Map<String, List<Map<String, Object>>> businessSnapshot() {
        Map<String, List<Map<String, Object>>> rows = new LinkedHashMap<>();
        for (String table : List.of("workout_plan", "workout_plan_day", "workout_plan_exercise",
                "workout_session", "workout_set_record", "workout_feedback", "agent_run",
                "agent_run_task", "agent_step", "agent_tool_call", "audit_log", "idempotency_record")) {
            String primaryKey = "agent_run_task".equals(table) ? "run_id" : "id";
            rows.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY " + primaryKey));
        }
        return rows;
    }

    record ReadTransaction(boolean active, boolean readOnly, Long remainingMs) { }

    /** Observes actual transaction state at MyBatis execution, without changing the SQL. */
    @Intercepts({
            @Signature(type = Executor.class, method = "query",
                    args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}),
            @Signature(type = Executor.class, method = "update",
                    args = {MappedStatement.class, Object.class})
    })
    static class QueryTransactionProbe implements Interceptor {
        private final DataSource source;
        final List<ReadTransaction> reads = new ArrayList<>();
        final List<String> writes = new ArrayList<>();

        QueryTransactionProbe(DataSource source) { this.source = source; }

        @Override
        public Object intercept(Invocation invocation) throws Throwable {
            if ("update".equals(invocation.getMethod().getName())) {
                writes.add(((MappedStatement) invocation.getArgs()[0]).getId());
            } else {
                Object resource = TransactionSynchronizationManager.getResource(source);
                Long remaining = resource instanceof ConnectionHolder holder && holder.hasTimeout()
                        ? holder.getTimeToLiveInMillis() : null;
                reads.add(new ReadTransaction(
                        TransactionSynchronizationManager.isActualTransactionActive(),
                        TransactionSynchronizationManager.isCurrentTransactionReadOnly(), remaining));
            }
            return invocation.proceed();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = {WorkoutSessionMapper.class, ExerciseMapper.class})
    @Import({WorkoutService.class, RecentWorkoutQueryService.class, MybatisPlusConfig.class})
    static class TestConfiguration {
        @Bean DataSource dataSource() {
            return new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        }
        @Bean(initMethod = "migrate") Flyway flyway(DataSource source) {
            return Flyway.configure().dataSource(source).locations("classpath:db/migration").load();
        }
        @Bean QueryTransactionProbe queryTransactionProbe(DataSource source) {
            return new QueryTransactionProbe(source);
        }
        @Bean SqlSessionFactory sqlSessionFactory(DataSource source, Flyway flyway,
                MybatisPlusInterceptor pagination, QueryTransactionProbe probe) throws Exception {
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
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
        @Bean Clock clock() { return Clock.systemUTC(); }
    }
}
