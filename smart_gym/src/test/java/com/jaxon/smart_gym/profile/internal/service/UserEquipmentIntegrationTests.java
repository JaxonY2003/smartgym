package com.jaxon.smart_gym.profile.internal.service;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import javax.sql.DataSource;

import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.profile.internal.dto.request.ReplaceUserEquipmentRequest;
import com.jaxon.smart_gym.profile.internal.dto.request.ReplaceUserEquipmentRequest.EquipmentItem;
import com.jaxon.smart_gym.profile.internal.mapper.UserEquipmentMapper;
import com.jaxon.smart_gym.training.internal.mapper.EquipmentMapper;

/** Runs against a disposable schema; never uses the application's datasource or secrets. */
@Testcontainers(disabledWithoutDocker = true)
@SpringJUnitConfig(UserEquipmentIntegrationTests.TestConfiguration.class)
class UserEquipmentIntegrationTests {

    private static final long USER = 1001L;
    private static final long OTHER_USER = 1002L;
    private static final long LEGACY_USER = 1003L;
    private static final long DUMBBELL = 9001L;
    private static final long BAND = 9002L;

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName("equipment_test");

    @Autowired
    private UserEquipmentService service;

    @Autowired
    private UserEquipmentMapper mapper;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM user_equipment WHERE user_id IN (?, ?)", USER, OTHER_USER);
        jdbc.update("DELETE FROM user_equipment_config WHERE user_id IN (?, ?)", USER, OTHER_USER);
        jdbc.update("DELETE FROM sys_user WHERE id IN (?, ?)", USER, OTHER_USER);
        for (long userId : List.of(USER, OTHER_USER)) {
            jdbc.update("""
                    INSERT INTO sys_user (id, account, password_hash, display_name)
                    VALUES (?, ?, 'test-only', '器械测试用户')
                    """, userId, "equipment-test-" + userId);
        }
        jdbc.update("UPDATE equipment SET status = 'ACTIVE' WHERE id IN (?, ?)", DUMBBELL, BAND);
    }

    @Test
    void migrationBackfillsExistingConfigurationPreservesQuantityAndDropsDefault() {
        var legacy = service.getConfiguration(LEGACY_USER);
        assertTrue(legacy.configured());
        assertEquals(4, legacy.items().getFirst().quantity());
        assertNull(jdbc.queryForObject("""
                SELECT COLUMN_DEFAULT FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND table_name = 'user_equipment'
                  AND column_name = 'quantity'
                """, String.class));
        assertThrows(DataAccessException.class, () -> jdbc.update("""
                INSERT INTO user_equipment (user_id, equipment_id)
                VALUES (?, ?)
                """, USER, BAND));
    }

    @Test
    void savesActualQuantitiesAndReplacesRatherThanMerges() {
        var saved = service.replaceConfiguration(USER, request(
                new EquipmentItem(DUMBBELL, 2), new EquipmentItem(BAND, 1)));
        assertTrue(saved.configured());
        assertEquals(List.of(2, 1), saved.items().stream().map(item -> item.quantity()).toList());
        assertEquals(2, jdbc.queryForObject("""
                SELECT quantity FROM user_equipment WHERE user_id = ? AND equipment_id = ?
                """, Integer.class, USER, DUMBBELL));

        service.replaceConfiguration(USER, request(new EquipmentItem(DUMBBELL, 4)));
        var replaced = service.getConfiguration(USER);
        assertEquals(1, replaced.items().size());
        assertEquals(4, replaced.items().getFirst().quantity());
    }

    @Test
    void explicitlyEmptyConfigurationStaysConfiguredWithoutChangingOtherUser() {
        service.replaceConfiguration(USER, request(new EquipmentItem(DUMBBELL, 2)));
        var cleared = service.replaceConfiguration(USER, request());
        assertTrue(cleared.configured());
        assertTrue(cleared.items().isEmpty());
        assertTrue(service.getConfiguration(USER).configured());
        assertFalse(service.getConfiguration(OTHER_USER).configured());
        assertTrue(service.getConfiguration(OTHER_USER).items().isEmpty());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {0, -1})
    void invalidQuantityLeavesExistingConfigurationUntouched(Integer quantity) {
        service.replaceConfiguration(USER, request(new EquipmentItem(DUMBBELL, 2)));
        BusinessException error = assertThrows(BusinessException.class, () ->
                service.replaceConfiguration(USER, request(new EquipmentItem(DUMBBELL, quantity))));
        assertEquals("VALIDATION_ERROR", error.getCode());
        assertEquals(2, service.getConfiguration(USER).items().getFirst().quantity());
    }

    @Test
    void duplicateEquipmentIsRejectedInsteadOfSilentlyDiscardingAQuantity() {
        BusinessException error = assertThrows(BusinessException.class, () -> service.replaceConfiguration(USER,
                request(new EquipmentItem(DUMBBELL, 2), new EquipmentItem(DUMBBELL, 4))));
        assertEquals("VALIDATION_ERROR", error.getCode());
        assertFalse(service.getConfiguration(USER).configured());
    }

    @Test
    void missingEquipmentDoesNotDeleteThePreviousConfiguration() {
        service.replaceConfiguration(USER, request(new EquipmentItem(DUMBBELL, 2)));
        BusinessException error = assertThrows(BusinessException.class, () ->
                service.replaceConfiguration(USER, request(new EquipmentItem(999999L, 1))));
        assertEquals("EQUIPMENT_NOT_FOUND", error.getCode());
        assertEquals(2, service.getConfiguration(USER).items().getFirst().quantity());
    }

    @Test
    void inactiveCatalogEntryRemainsVisibleButCannotBeSubmittedAgain() {
        service.replaceConfiguration(USER, request(new EquipmentItem(DUMBBELL, 2)));
        jdbc.update("UPDATE equipment SET status = 'INACTIVE' WHERE id = ?", DUMBBELL);
        var existing = service.getConfiguration(USER);
        assertEquals("INACTIVE", existing.items().getFirst().catalogStatus());
        assertEquals(2, existing.items().getFirst().quantity());
        BusinessException error = assertThrows(BusinessException.class, () ->
                service.replaceConfiguration(USER, request(new EquipmentItem(DUMBBELL, 4))));
        assertEquals("EQUIPMENT_UNAVAILABLE", error.getCode());
        assertEquals(2, service.getConfiguration(USER).items().getFirst().quantity());
    }

    @Test
    void readingAndReplacingEquipmentAreScopedToTheCurrentUser() {
        service.replaceConfiguration(USER, request(new EquipmentItem(DUMBBELL, 2)));
        service.replaceConfiguration(OTHER_USER, request(new EquipmentItem(DUMBBELL, 4)));
        assertEquals(2, service.getConfiguration(USER).items().getFirst().quantity());
        assertEquals(4, service.getConfiguration(OTHER_USER).items().getFirst().quantity());
        service.replaceConfiguration(USER, request());
        assertEquals(4, service.getConfiguration(OTHER_USER).items().getFirst().quantity());
    }

    @Test
    void insertFailureRollsBackDeletionAndEarlierInserts() {
        service.replaceConfiguration(USER, request(new EquipmentItem(DUMBBELL, 2)));
        jdbc.execute("""
                ALTER TABLE user_equipment
                ADD CONSTRAINT fail_band_insert CHECK (equipment_id <> 9002)
                """);
        try {
            assertThrows(DataAccessException.class, () -> service.replaceConfiguration(USER,
                    request(new EquipmentItem(DUMBBELL, 4), new EquipmentItem(BAND, 1))));
            var original = service.getConfiguration(USER);
            assertTrue(original.configured());
            assertEquals(1, original.items().size());
            assertEquals(DUMBBELL, original.items().getFirst().equipmentId());
            assertEquals(2, original.items().getFirst().quantity());
        } finally {
            jdbc.execute("ALTER TABLE user_equipment DROP CHECK fail_band_insert");
        }
    }

    @Test
    void concurrentReplacementsWaitForTheSameOwnerLock() throws Exception {
        CountDownLatch firstLocked = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> new TransactionTemplate(transactionManager).execute(status -> {
                assertEquals(USER, mapper.lockOwnerForEquipmentChange(USER));
                firstLocked.countDown();
                await(releaseFirst);
                return service.replaceConfiguration(USER, request(new EquipmentItem(DUMBBELL, 2)));
            }));
            assertTrue(firstLocked.await(5, TimeUnit.SECONDS));
            var second = executor.submit(() -> {
                secondStarted.countDown();
                return service.replaceConfiguration(USER, request(new EquipmentItem(BAND, 3)));
            });
            assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
            assertThrows(TimeoutException.class, () -> second.get(250, TimeUnit.MILLISECONDS));
            releaseFirst.countDown();
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
            var finalConfiguration = service.getConfiguration(USER);
            assertEquals(1, finalConfiguration.items().size());
            assertEquals(BAND, finalConfiguration.items().getFirst().equipmentId());
            assertEquals(3, finalConfiguration.items().getFirst().quantity());
        } finally {
            releaseFirst.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    private static ReplaceUserEquipmentRequest request(EquipmentItem... items) {
        return new ReplaceUserEquipmentRequest(List.of(items));
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for test transaction");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = {UserEquipmentMapper.class, EquipmentMapper.class})
    static class TestConfiguration {

        @Bean
        DataSource dataSource() {
            return new DriverManagerDataSource(
                    MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        }

        @Bean(initMethod = "migrate")
        Flyway flyway(DataSource dataSource) {
            Flyway.configure().dataSource(dataSource).target("15").load().migrate();
            JdbcTemplate fixture = new JdbcTemplate(dataSource);
            fixture.update("""
                    INSERT INTO sys_user (id, account, password_hash, display_name)
                    VALUES (?, 'legacy-equipment-user', 'test-only', '旧配置用户')
                    """, LEGACY_USER);
            fixture.update("""
                    INSERT INTO equipment (id, name, category) VALUES
                    (?, '测试哑铃', 'FREE_WEIGHT'), (?, '测试弹力带', 'ACCESSORY')
                    """, DUMBBELL, BAND);
            fixture.update("""
                    INSERT INTO user_equipment (user_id, equipment_id, quantity)
                    VALUES (?, ?, 4)
                    """, LEGACY_USER, DUMBBELL);
            return Flyway.configure().dataSource(dataSource).load();
        }

        @Bean
        SqlSessionFactory sqlSessionFactory(DataSource dataSource, Flyway flyway) throws Exception {
            MybatisConfiguration configuration = new MybatisConfiguration();
            configuration.setMapUnderscoreToCamelCase(true);
            MybatisSqlSessionFactoryBean factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(dataSource);
            factory.setConfiguration(configuration);
            return factory.getObject();
        }

        @Bean
        PlatformTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }

        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }

        @Bean
        UserEquipmentService userEquipmentService(
                UserEquipmentMapper userEquipmentMapper,
                EquipmentMapper equipmentMapper) {
            return new UserEquipmentService(userEquipmentMapper, equipmentMapper);
        }
    }
}
