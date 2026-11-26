package com.jaxon.smart_gym.profile.internal.service;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

import javax.sql.DataSource;

import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.profile.internal.dto.HealthConstraintCommand;
import com.jaxon.smart_gym.profile.internal.dto.MemberProfileCommand;
import com.jaxon.smart_gym.profile.internal.dto.request.ReplaceUserEquipmentRequest;
import com.jaxon.smart_gym.profile.internal.mapper.MemberProfileMapper;
import com.jaxon.smart_gym.profile.internal.mapper.UserEquipmentMapper;
import com.jaxon.smart_gym.training.internal.mapper.EquipmentMapper;
import com.jaxon.smart_gym.workout.internal.mapper.WorkoutPlanMapper;

/** Real user locks and transactions in disposable MySQL. No application server or model calls. */
@Testcontainers(disabledWithoutDocker = true)
@SpringJUnitConfig(HealthProfileLockIntegrationTests.TestConfiguration.class)
class HealthProfileLockIntegrationTests {
    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName("profile_lock_test").withCommand("--skip-log-bin");

    @Autowired HealthProfileService service;
    @Autowired UserEquipmentService equipment;
    @Autowired MemberProfileMapper profiles;
    @Autowired UserEquipmentMapper equipmentMapper;
    @Autowired WorkoutPlanMapper plans;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    Long user;

    @BeforeEach
    void setUp() {
        removeFaults();
        user = createUser();
    }

    @AfterEach
    void removeFaults() {
        for (String trigger : List.of("fail_profile_goal", "fail_profile_constraint")) {
            jdbc.execute("DROP TRIGGER IF EXISTS " + trigger);
        }
    }

    @Test
    void servicesHaveTransactionProxiesAndAllMigrationsAreApplied() {
        assertTrue(AopUtils.isAopProxy(service));
        assertTrue(AopUtils.isAopProxy(equipment));
        assertEquals("21", jdbc.queryForObject(
                "SELECT version FROM flyway_schema_history WHERE success=1 AND version='21'", String.class));
        assertEquals("WORKOUT_CATALOG", jdbc.queryForObject(
                "SELECT lock_scope FROM agent_workout_catalog_guard WHERE id=1", String.class));
    }

    @Test
    void profileMapperExecutesRealLockingSql() {
        assertEquals(user, tx().execute(status -> profiles.lockOwnerForProfileChange(user)));
    }

    @Test
    void savesFirstProfileAndNormalizedGoals() {
        var saved = service.saveProfile(user, command("INTERMEDIATE", List.of(" fat_loss ")));
        assertEquals(user, saved.userId());
        assertEquals("INTERMEDIATE", saved.trainingExperience());
        assertEquals(List.of("FAT_LOSS"), saved.goals());
        assertEquals(1L, count("member_profile"));
        assertEquals(1L, count("training_goal"));
    }

    @Test
    void replacesExistingProfileAndGoalsWithoutCreatingSecondProfile() {
        seedProfile();
        Long id = jdbc.queryForObject("SELECT id FROM member_profile WHERE user_id=?", Long.class, user);
        var saved = service.saveProfile(user, command("INTERMEDIATE", List.of("FAT_LOSS")));
        assertEquals("INTERMEDIATE", saved.trainingExperience());
        assertEquals(List.of("FAT_LOSS"), saved.goals());
        assertNull(saved.medicalNotice());
        assertEquals(id, jdbc.queryForObject("SELECT id FROM member_profile WHERE user_id=?", Long.class, user));
        assertEquals("INACTIVE", jdbc.queryForObject(
                "SELECT status FROM training_goal WHERE user_id=? AND goal_type='MUSCLE_GAIN'", String.class, user));
    }

    @Test
    void firstConstraintCreatesProfileAndPreservesDefaultActiveSemantics() {
        var saved = service.replaceHealthConstraints(user, List.of(constraint("新限制", null)), "虚构说明");
        assertEquals(1, saved.size());
        assertTrue(saved.getFirst().getActive());
        assertEquals("新限制", saved.getFirst().getDescription());
        assertEquals("虚构说明", service.getProfile(user).medicalNotice());
        assertEquals(1L, count("member_profile"));
    }

    @Test
    void replacementDeactivatesOldConstraintsAndPreservesProfileFields() {
        seedProfile();
        seedConstraint();
        var saved = service.replaceHealthConstraints(user, List.of(constraint("新限制", true)), "新说明");
        assertEquals(1, saved.size());
        assertEquals("BEGINNER", service.getProfile(user).trainingExperience());
        assertEquals("新说明", service.getProfile(user).medicalNotice());
        assertEquals(2L, count("health_constraint"));
        assertEquals(List.of("新限制"), service.listHealthConstraints(user).stream().map(item -> item.getDescription()).toList());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void nullOrEmptyConstraintListClearsExistingConstraints(boolean useNull) {
        seedProfile();
        seedConstraint();
        assertTrue(service.replaceHealthConstraints(user, useNull ? null : List.of(), "清空后的虚构说明").isEmpty());
        assertTrue(service.listHealthConstraints(user).isEmpty());
        assertEquals("清空后的虚构说明", service.getProfile(user).medicalNotice());
    }

    @ParameterizedTest
    @MethodSource("invalidUsers")
    void invalidOrMissingUserCannotWrite(String operation, Long invalidUser) {
        var before = snapshot();
        var error = assertThrows(BusinessException.class, () -> write(operation, invalidUser));
        assertEquals("AUTH_TOKEN_INVALID", error.getCode());
        assertEquals(HttpStatus.UNAUTHORIZED, error.getStatus());
        assertEquals(before, snapshot());
    }

    static Stream<Arguments> invalidUsers() {
        return Stream.of("PROFILE", "CONSTRAINTS").flatMap(operation ->
                Stream.of((Long) null, 0L, -1L, 999999999L).map(id -> Arguments.of(operation, id)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PROFILE", "CONSTRAINTS"})
    void deletedUserCannotWrite(String operation) {
        seedProfile();
        jdbc.update("UPDATE sys_user SET deleted_at=CURRENT_TIMESTAMP(3) WHERE id=?", user);
        var before = snapshot();
        var error = assertThrows(BusinessException.class, () -> write(operation, user));
        assertEquals("AUTH_TOKEN_INVALID", error.getCode());
        assertEquals(HttpStatus.UNAUTHORIZED, error.getStatus());
        assertEquals(before, snapshot());
    }

    @ParameterizedTest
    @ValueSource(strings = {"PROFILE", "CONSTRAINTS"})
    void joiningReadOnlyTransactionFailsBeforeWriting(String operation) {
        var before = snapshot();
        var readOnly = tx();
        readOnly.setReadOnly(true);
        var error = assertThrows(IllegalStateException.class,
                () -> readOnly.execute(status -> write(operation, user)));
        assertTrue(error.getMessage().contains("只读事务"));
        assertEquals(before, snapshot());
    }

    @ParameterizedTest
    @ValueSource(strings = {"PROFILE", "CONSTRAINTS"})
    void bypassingSpringProxyWithoutTransactionFailsBeforeSql(String operation) {
        HealthProfileService target = AopTestUtils.getTargetObject(service);
        var before = snapshot();
        var error = assertThrows(IllegalStateException.class, () -> {
            if (operation.equals("PROFILE")) target.saveProfile(user, command("BEGINNER", List.of()));
            else target.replaceHealthConstraints(user, List.of(), null);
        });
        assertTrue(error.getMessage().contains("事务"));
        assertEquals(before, snapshot());
    }

    @ParameterizedTest
    @CsvSource({"PLAN,PROFILE", "PLAN,CONSTRAINTS", "EQUIPMENT,PROFILE", "EQUIPMENT,CONSTRAINTS"})
    void profileWritersWaitForExistingPlanOrEquipmentOwnerLock(String ownerLock, String operation) throws Exception {
        var before = snapshot();
        var executor = Executors.newSingleThreadExecutor();
        try {
            var future = tx().execute(status -> {
                Long locked = ownerLock.equals("PLAN") ? plans.lockOwnerForPlanChange(user)
                        : equipmentMapper.lockOwnerForEquipmentChange(user);
                assertEquals(user, locked);
                CountDownLatch started = new CountDownLatch(1);
                var pending = executor.submit(() -> {
                    started.countDown();
                    return write(operation, user);
                });
                await(started);
                assertThrows(TimeoutException.class, () -> pending.get(300, TimeUnit.MILLISECONDS),
                        "写入应等待既有用户锁，不能提前完成或报 SQL 错误");
                assertEquals(before, snapshot());
                return pending;
            });
            assertNotNull(future.get(10, TimeUnit.SECONDS));
            assertEquals(1L, count("member_profile"));
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @ParameterizedTest
    @CsvSource({"PROFILE,PLAN", "PROFILE,EQUIPMENT", "CONSTRAINTS,PLAN", "CONSTRAINTS,EQUIPMENT"})
    void profileWriterKeepsUserLockUntilOuterTransactionCompletes(String operation, String waiter) throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        try {
            var future = tx().execute(status -> {
                assertNotNull(write(operation, user));
                CountDownLatch started = new CountDownLatch(1);
                var pending = executor.submit(() -> {
                    started.countDown();
                    if (waiter.equals("PLAN")) return tx().execute(other -> plans.lockOwnerForPlanChange(user));
                    return equipment.replaceConfiguration(user, new ReplaceUserEquipmentRequest(List.of()));
                });
                await(started);
                assertThrows(TimeoutException.class, () -> pending.get(300, TimeUnit.MILLISECONDS));
                return pending;
            });
            assertNotNull(future.get(10, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void concurrentProfileAndConstraintWritesSerializeBeforeReadingMissingProfile() throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        try {
            var future = tx().execute(status -> {
                assertEquals(user, plans.lockOwnerForPlanChange(user));
                CountDownLatch started = new CountDownLatch(1);
                var pending = executor.submit(() -> {
                    started.countDown();
                    return service.replaceHealthConstraints(user, List.of(constraint("并发限制", true)), "并发说明");
                });
                await(started);
                assertThrows(TimeoutException.class, () -> pending.get(300, TimeUnit.MILLISECONDS));
                service.saveProfile(user, command("INTERMEDIATE", List.of("FAT_LOSS")));
                return pending;
            });
            assertEquals(1, future.get(10, TimeUnit.SECONDS).size());
            assertEquals(1L, count("member_profile"));
            assertEquals("INTERMEDIATE", service.getProfile(user).trainingExperience());
            assertEquals("并发说明", service.getProfile(user).medicalNotice());
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"PROFILE", "CONSTRAINTS"})
    void holdingOneUsersLockDoesNotBlockDifferentUser(String operation) throws Exception {
        Long otherUser = createUser();
        var executor = Executors.newSingleThreadExecutor();
        try {
            tx().executeWithoutResult(status -> {
                assertEquals(user, plans.lockOwnerForPlanChange(user));
                var future = executor.submit(() -> write(operation, otherUser));
                try { assertNotNull(future.get(5, TimeUnit.SECONDS)); }
                catch (Exception failure) { throw new AssertionError(failure); }
            });
            assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM member_profile WHERE user_id=?", Long.class, otherUser));
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"PROFILE", "CONSTRAINTS"})
    void businessFailureRollsBackAllRelatedRowsAndReleasesUserLockForRetry(String operation) throws Exception {
        seedProfile();
        seedConstraint();
        var before = snapshot();
        if (operation.equals("PROFILE")) {
            jdbc.execute("""
                    CREATE TRIGGER fail_profile_goal BEFORE INSERT ON training_goal FOR EACH ROW
                    BEGIN IF NEW.goal_type='MAINTENANCE' THEN
                    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='profile lock acceptance failure'; END IF; END
                    """);
        } else {
            jdbc.execute("""
                    CREATE TRIGGER fail_profile_constraint BEFORE INSERT ON health_constraint FOR EACH ROW
                    BEGIN IF NEW.description='注入失败' THEN
                    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='profile lock acceptance failure'; END IF; END
                    """);
        }
        var error = assertThrows(DataAccessException.class, () -> {
            if (operation.equals("PROFILE")) service.saveProfile(user,
                    command("ADVANCED", List.of("FAT_LOSS", "MAINTENANCE")));
            else service.replaceHealthConstraints(user,
                    List.of(constraint("已写入但应回滚", true), constraint("注入失败", true)), "应回滚的说明");
        });
        assertTrue(error.getMostSpecificCause().getMessage().contains("profile lock acceptance failure"),
                "必须真正到达注入点，不能把锁 SQL 失败当作回滚验证成功");
        assertEquals(before, snapshot());
        removeFaults();
        var executor = Executors.newSingleThreadExecutor();
        try {
            assertNotNull(executor.submit(() -> write(operation, user)).get(5, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    private Object write(String operation, Long owner) {
        return switch (operation) {
            case "PROFILE" -> service.saveProfile(owner, command("INTERMEDIATE", List.of("FAT_LOSS")));
            case "CONSTRAINTS" -> service.replaceHealthConstraints(owner, List.of(constraint("新限制", true)), "虚构说明");
            default -> throw new IllegalArgumentException(operation);
        };
    }

    private TransactionTemplate tx() { return new TransactionTemplate(transactions); }

    private Long createUser() {
        String account = "profile_lock_" + UUID.randomUUID();
        jdbc.update("INSERT INTO sys_user(account,password_hash,display_name) VALUES (?,'unused','虚构锁验收用户')", account);
        return jdbc.queryForObject("SELECT id FROM sys_user WHERE account=?", Long.class, account);
    }

    private void seedProfile() {
        jdbc.update("""
                INSERT INTO member_profile(user_id,training_experience,weekly_training_days,max_session_minutes,medical_notice)
                VALUES (?,'BEGINNER',3,45,'旧说明')
                """, user);
        jdbc.update("INSERT INTO training_goal(user_id,goal_type,status) VALUES (?,'MUSCLE_GAIN','ACTIVE')", user);
    }

    private void seedConstraint() {
        jdbc.update("INSERT INTO health_constraint(user_id,constraint_type,description,active) VALUES (?,'INJURY','旧限制',1)", user);
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE user_id=?", Long.class, user);
    }

    private Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<>();
        for (String table : List.of("member_profile", "training_goal", "health_constraint")) {
            result.put(table, jdbc.queryForList("SELECT * FROM " + table + " WHERE user_id=? ORDER BY id", user));
        }
        return result;
    }

    private static MemberProfileCommand command(String experience, List<String> goals) {
        return new MemberProfileCommand("UNKNOWN", LocalDate.of(2000, 1, 1), new BigDecimal("170.00"),
                new BigDecimal("65.00"), experience, 3, 45, goals, null, "虚构测试档案");
    }

    private static HealthConstraintCommand constraint(String description, Boolean active) {
        return new HealthConstraintCommand("INJURY", "KNEE", "LOW", description, active,
                LocalDate.of(2026, 11, 16), LocalDate.of(2026, 12, 1));
    }

    private static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(5, TimeUnit.SECONDS)); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new AssertionError(error); }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = {MemberProfileMapper.class, WorkoutPlanMapper.class, EquipmentMapper.class})
    @Import({HealthProfileService.class, UserEquipmentService.class})
    static class TestConfiguration {
        @Bean DataSource dataSource() {
            return new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        }
        @Bean(initMethod = "migrate") Flyway flyway(DataSource source) {
            return Flyway.configure().dataSource(source).load();
        }
        @Bean SqlSessionFactory sqlSessionFactory(DataSource source, Flyway flyway) throws Exception {
            var configuration = new MybatisConfiguration();
            configuration.setMapUnderscoreToCamelCase(true);
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(source);
            factory.setConfiguration(configuration);
            return factory.getObject();
        }
        @Bean PlatformTransactionManager transactionManager(DataSource source) {
            return new DataSourceTransactionManager(source);
        }
        @Bean JdbcTemplate jdbcTemplate(DataSource source) { return new JdbcTemplate(source); }
    }
}
