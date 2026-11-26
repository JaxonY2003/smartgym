package com.jaxon.smart_gym.workout.internal.service;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import javax.sql.DataSource;

import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.jaxon.smart_gym.training.internal.mapper.ExerciseMapper;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest.WorkoutPlanDayRequest;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest.WorkoutPlanExerciseRequest;
import com.jaxon.smart_gym.workout.internal.dto.response.WorkoutPlanResponse;
import com.jaxon.smart_gym.workout.internal.mapper.WorkoutPlanMapper;

import tools.jackson.databind.json.JsonMapper;

/**
 * 验证 Agent 计划保存入口：
 * - 真实 Spring 事务代理。
 * - 真实 MyBatis 和 MySQL。
 * - 使用独立临时数据库。
 * - 不调用模型，不连接开发库。
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringJUnitConfig(AgentWorkoutPlanPersistenceTests.TestConfiguration.class)
class AgentWorkoutPlanPersistenceTests {

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName("agent_plan_persistence_test")
            .withCommand("--skip-log-bin");

    // 当前种子及 V18 中的标准俯卧撑。
    private static final Long EXERCISE_ID = 1L;

    private static final List<String> WARNINGS = List.of("本计划未设置目标负重");

    private static final List<String> ASSUMPTIONS = List.of("采用一周训练模板");

    @Autowired
    WorkoutService workoutService;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    private TransactionTemplate transaction;

    private Long userId;

    @BeforeEach
    void setUp() {
        transaction = new TransactionTemplate(transactionManager);

        // 每个测试独立创建用户，避免互相依赖业务数据。
        String account = "agent_plan_test_" + UUID.randomUUID();

        jdbc.update("""
                INSERT INTO sys_user (
                    account,
                    password_hash,
                    display_name
                )
                VALUES (?, 'unused_test_hash', '计划持久化测试')
                """, account);

        userId = jdbc.queryForObject(
                "SELECT id FROM sys_user WHERE account = ?",
                Long.class,
                account);
    }

    @Test
    void savesAgentMetadataAndCompletePlan() {
        String runId = newRunId();

        WorkoutPlanResponse saved = Objects.requireNonNull(
                transaction.execute(status -> workoutService.createConfirmedAgentPlan(
                        userId,
                        runId,
                        request(),
                        WARNINGS,
                        ASSUMPTIONS)));

        assertEquals("AGENT", saved.source());
        assertEquals("DRAFT", saved.status());
        assertEquals(Integer.valueOf(1), saved.version());
        assertEquals(WARNINGS, saved.warnings());
        assertEquals(ASSUMPTIONS, saved.assumptions());

        assertEquals(1, saved.days().size());
        assertEquals(
                1,
                saved.days().getFirst().exercises().size());

        assertEquals(
                EXERCISE_ID,
                saved.days()
                        .getFirst()
                        .exercises()
                        .getFirst()
                        .exerciseId());

        assertEquals(
                runId,
                jdbc.queryForObject("""
                        SELECT confirmed_run_id
                        FROM workout_plan
                        WHERE id = ?
                        """,
                        String.class,
                        saved.id()));

        assertEquals(
                userId,
                jdbc.queryForObject("""
                        SELECT created_by_user_id
                        FROM workout_plan
                        WHERE id = ?
                        """,
                        Long.class,
                        saved.id()));

        assertEquals(
                1L,
                count("""
                        SELECT COUNT(*)
                        FROM workout_plan_day
                        WHERE plan_id = ?
                        """, saved.id()));

        assertEquals(
                1L,
                count("""
                        SELECT COUNT(*)
                        FROM workout_plan_exercise
                        WHERE plan_day_id = ?
                        """, saved.days().getFirst().id()));
    }

    @Test
    void rejectsCallWithoutOuterTransaction() {
        List<Long> before = tableCounts();

        assertThrows(
                IllegalTransactionStateException.class,
                () -> workoutService.createConfirmedAgentPlan(
                        userId,
                        newRunId(),
                        request(),
                        WARNINGS,
                        ASSUMPTIONS));

        assertEquals(before, tableCounts());
    }

    @Test
    void outerFailureRollsBackPlanAndAllChildren() {
        List<Long> before = tableCounts();

        assertThrows(
                IllegalStateException.class,
                () -> transaction.executeWithoutResult(status -> {
                    WorkoutPlanResponse saved = workoutService.createConfirmedAgentPlan(
                            userId,
                            newRunId(),
                            request(),
                            WARNINGS,
                            ASSUMPTIONS);

                    // 证明计划此时确实已写入当前事务。
                    assertEquals(
                            1L,
                            count("""
                                    SELECT COUNT(*)
                                    FROM workout_plan
                                    WHERE id = ?
                                    """, saved.id()));

                    // 模拟后续 Run 或审计处理失败。
                    throw new IllegalStateException(
                            "模拟确认后续步骤失败");
                }));

        // 主表、训练日、动作表都不能增加记录。
        assertEquals(before, tableCounts());
    }

    @Test
    void metadataUpdateFailureRollsBackInitialPlanInsert() {
        List<Long> before = tableCounts();

        jdbc.execute("""
                CREATE TRIGGER fail_agent_plan_metadata
                BEFORE UPDATE ON workout_plan
                FOR EACH ROW
                SIGNAL SQLSTATE '45000'
                SET MESSAGE_TEXT = 'test metadata write failure'
                """);

        try {
            assertThrows(
                    DataAccessException.class,
                    () -> transaction.executeWithoutResult(status -> workoutService.createConfirmedAgentPlan(
                            userId,
                            newRunId(),
                            request(),
                            WARNINGS,
                            ASSUMPTIONS)));
        } finally {
            jdbc.execute(
                    "DROP TRIGGER IF EXISTS fail_agent_plan_metadata");
        }

        assertEquals(before, tableCounts());
    }

    @Test
    void sameRunCannotCreateAnotherPlan() {
        String runId = newRunId();

        WorkoutPlanResponse first = Objects.requireNonNull(
                transaction.execute(status -> workoutService.createConfirmedAgentPlan(
                        userId,
                        runId,
                        request(),
                        WARNINGS,
                        ASSUMPTIONS)));

        List<Long> beforeSecondAttempt = tableCounts();

        assertThrows(
                DataIntegrityViolationException.class,
                () -> transaction.executeWithoutResult(status -> workoutService.createConfirmedAgentPlan(
                        userId,
                        runId,
                        request(),
                        WARNINGS,
                        ASSUMPTIONS)));

        // 第二次创建的主表和明细必须全部回滚。
        assertEquals(beforeSecondAttempt, tableCounts());

        assertEquals(
                1L,
                count("""
                        SELECT COUNT(*)
                        FROM workout_plan
                        WHERE confirmed_run_id = ?
                        """, runId));

        assertEquals(
                first.id(),
                jdbc.queryForObject("""
                        SELECT id
                        FROM workout_plan
                        WHERE confirmed_run_id = ?
                        """,
                        Long.class,
                        runId));
    }

    @Test
    void manualCreationStillAllowsMultiplePlansWithoutRunId() {
        WorkoutPlanResponse first = workoutService.createPlan(userId, request());

        WorkoutPlanResponse second = workoutService.createPlan(userId, request());

        assertNotEquals(first.id(), second.id());

        assertEquals("MANUAL", first.source());
        assertEquals("MANUAL", second.source());
        assertEquals("DRAFT", first.status());
        assertEquals("DRAFT", second.status());

        assertEquals(
                2L,
                count("""
                        SELECT COUNT(*)
                        FROM workout_plan
                        WHERE user_id = ?
                          AND confirmed_run_id IS NULL
                        """, userId));
    }

    private WorkoutPlanCreateRequest request() {
        LocalDate startsOn = LocalDate.of(2026, 11, 16);

        WorkoutPlanExerciseRequest exercise = new WorkoutPlanExerciseRequest(
                EXERCISE_ID,
                3,
                8,
                12,
                null,
                90,
                null,
                null);

        WorkoutPlanDayRequest day = new WorkoutPlanDayRequest(
                1,
                "周一训练",
                30,
                null,
                List.of(exercise));

        return new WorkoutPlanCreateRequest(
                "Agent 持久化测试计划",
                "MUSCLE_GAIN",
                startsOn,
                startsOn.plusDays(6),
                1,
                1,
                List.of(day));
    }

    private String newRunId() {
        return "run_" + UUID.randomUUID();
    }

    private List<Long> tableCounts() {
        return List.of(
                count("SELECT COUNT(*) FROM workout_plan"),
                count("SELECT COUNT(*) FROM workout_plan_day"),
                count("SELECT COUNT(*) FROM workout_plan_exercise"));
    }

    private long count(String sql, Object... args) {
        return Objects.requireNonNull(
                jdbc.queryForObject(sql, Long.class, args));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = {
            WorkoutPlanMapper.class,
            ExerciseMapper.class
    })
    @Import(WorkoutService.class)
    static class TestConfiguration {

        @Bean
        DataSource dataSource() {
            return new DriverManagerDataSource(
                    MYSQL.getJdbcUrl(),
                    MYSQL.getUsername(),
                    MYSQL.getPassword());
        }

        @Bean(initMethod = "migrate")
        Flyway flyway(DataSource source) {
            return Flyway.configure()
                    .dataSource(source)
                    .locations("classpath:db/migration")
                    .load();
        }

        @Bean
        SqlSessionFactory sqlSessionFactory(
                DataSource source,
                Flyway flyway) throws Exception {

            // Flyway 参数用于确保迁移完成后再创建 MyBatis。
            MybatisConfiguration configuration = new MybatisConfiguration();

            configuration.setMapUnderscoreToCamelCase(true);

            MybatisSqlSessionFactoryBean factory = new MybatisSqlSessionFactoryBean();

            factory.setDataSource(source);
            factory.setConfiguration(configuration);

            return factory.getObject();
        }

        @Bean
        PlatformTransactionManager transactionManager(
                DataSource source) {
            return new DataSourceTransactionManager(source);
        }

        @Bean
        JdbcTemplate jdbcTemplate(DataSource source) {
            return new JdbcTemplate(source);
        }

        @Bean
        JsonMapper jsonMapper() {
            return JsonMapper.builder().build();
        }

        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }
    }
}