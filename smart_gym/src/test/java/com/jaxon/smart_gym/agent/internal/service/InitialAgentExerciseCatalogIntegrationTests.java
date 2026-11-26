package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import javax.sql.DataSource;

import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;
import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext.EquipmentSnapshot;
import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext.HealthConstraintSnapshot;
import com.jaxon.smart_gym.agent.internal.model.WorkoutCandidateSelection;
import com.jaxon.smart_gym.agent.internal.model.WorkoutCandidateSelection.Status;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements.EquipmentScope;
import com.jaxon.smart_gym.profile.internal.service.AvoidedExerciseService;
import com.jaxon.smart_gym.training.internal.mapper.*;
import tools.jackson.databind.json.JsonMapper;

/** 执行真实种子迁移和 V18，再通过真实 Mapper 验证三个动作的器械门槛。 */
@Testcontainers(disabledWithoutDocker = true)
@SpringJUnitConfig(InitialAgentExerciseCatalogIntegrationTests.TestConfiguration.class)
class InitialAgentExerciseCatalogIntegrationTests {
    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName("initial_agent_exercise_test");

    @Autowired WorkoutExerciseCandidateLoader loader;
    @Autowired JdbcTemplate jdbc;

    @Test
    void migrationApprovesExactlyThreeVariantsAndPreservesOtherMetadata() {
        assertEquals("18", jdbc.queryForObject("""
                SELECT version FROM flyway_schema_history
                WHERE success=TRUE ORDER BY installed_rank DESC LIMIT 1
                """, String.class));
        assertEquals(Set.of("俯卧撑", "高脚杯深蹲", "哑铃侧平举"),
                Set.copyOf(jdbc.queryForList("SELECT name FROM exercise WHERE agent_plan_eligible=1", String.class)));
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM exercise WHERE agent_plan_eligible=1", Integer.class));
        assertEquals(14, jdbc.queryForObject("SELECT COUNT(*) FROM exercise WHERE agent_plan_eligible=0", Integer.class));
        assertEquals(1, quantity("高脚杯深蹲", "哑铃"));
        assertEquals(2, quantity("哑铃侧平举", "哑铃"));
        assertNull(quantity("俯卧撑", "徒手"));
        assertNull(quantity("哑铃卧推", "哑铃"));
        assertEquals("急性肩部疼痛", jdbc.queryForObject("""
                SELECT JSON_UNQUOTE(JSON_EXTRACT(contraindications_json,'$[0]'))
                FROM exercise WHERE name='俯卧撑'
                """, String.class));
    }

    @Test
    void explicitBodyweightWorksWithoutEquipmentConfiguration() {
        var result = load(false, List.of(), EquipmentScope.BODYWEIGHT_ONLY, List.of());
        assertEquals(Status.READY, result.status());
        assertEquals(Set.of("俯卧撑"), names(result));
    }

    @Test
    void configuredEmptyProfileOnlyOffersPushup() {
        var result = load(true, List.of(), EquipmentScope.PROFILE, List.of());
        assertEquals(Status.READY, result.status());
        assertEquals(Set.of("俯卧撑"), names(result));
    }

    @Test
    void oneDumbbellOffersGobletSquatButNotBilateralRaise() {
        var result = load(true, List.of(dumbbells(1)), EquipmentScope.PROFILE, List.of());
        assertEquals(Status.READY, result.status());
        assertEquals(Set.of("俯卧撑", "高脚杯深蹲"), names(result));
        assertEquals(1, result.excluded().size());
        assertTrue(result.excluded().getFirst().reason().contains("需要 2"));
    }

    @Test
    void twoDumbbellsOfferAllThreeWithExactRequirements() {
        var result = load(true, List.of(dumbbells(2)), EquipmentScope.PROFILE, List.of());
        assertEquals(Status.READY, result.status());
        assertEquals(Set.of("俯卧撑", "高脚杯深蹲", "哑铃侧平举"), names(result));
        assertTrue(result.excluded().isEmpty());
        for (var candidate : result.candidates()) {
            if (candidate.name().equals("俯卧撑")) {
                assertTrue(candidate.requiredEquipment().isEmpty());
            } else {
                assertEquals(1, candidate.requiredEquipment().size());
                assertEquals(candidate.name().equals("高脚杯深蹲") ? 1 : 2,
                        candidate.requiredEquipment().getFirst().requiredQuantity());
            }
        }
    }

    @Test
    void bodyweightOnlyIgnoresOwnedDumbbells() {
        assertEquals(Set.of("俯卧撑"), names(load(true, List.of(dumbbells(2)),
                EquipmentScope.BODYWEIGHT_ONLY, List.of())));
    }

    @Test
    void profileStillRequiresConfiguration() {
        assertEquals(Status.NEEDS_CLARIFICATION,
                load(false, List.of(), EquipmentScope.PROFILE, List.of()).status());
    }

    @Test
    void healthConstraintsStillRequireReviewAfterCatalogApproval() {
        var constraint = new HealthConstraintSnapshot("PAIN", "肩部", "MILD", "测试限制");
        var result = load(true, List.of(dumbbells(2)), EquipmentScope.PROFILE, List.of(constraint));
        assertEquals(Status.REQUIRES_REVIEW, result.status());
        assertTrue(result.candidates().isEmpty());
    }

    private EquipmentSnapshot dumbbells(int quantity) {
        Long id = jdbc.queryForObject("SELECT id FROM equipment WHERE name='哑铃'", Long.class);
        return new EquipmentSnapshot(id, "哑铃", quantity);
    }

    private Integer quantity(String exercise, String equipment) {
        return jdbc.queryForObject("""
                SELECT ee.required_quantity FROM exercise_equipment ee
                JOIN exercise e ON e.id=ee.exercise_id JOIN equipment q ON q.id=ee.equipment_id
                WHERE e.name=? AND q.name=? AND ee.required=1
                """, Integer.class, exercise, equipment);
    }

    private Set<String> names(WorkoutCandidateSelection result) {
        return result.candidates().stream().map(candidate -> candidate.name()).collect(Collectors.toSet());
    }

    private WorkoutCandidateSelection load(boolean configured, List<EquipmentSnapshot> equipment,
            EquipmentScope scope, List<HealthConstraintSnapshot> constraints) {
        var date = LocalDate.of(2026, 11, 16);
        var context = new HealthCoachContext(1L, date, "Asia/Shanghai", null, null, null, null,
                "BEGINNER", 3, 45, List.of("MUSCLE_GAIN"), constraints, configured, equipment, List.of());
        var requirements = new WorkoutPlanRequirements("MUSCLE_GAIN", date, date.plusDays(6), 1,
                3, 45, List.of(1, 3, 5), scope);
        return loader.load(context, requirements);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = ExerciseMapper.class)
    static class TestConfiguration {
        @Bean DataSource dataSource() {
            return new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        }
        @Bean(initMethod = "migrate") Flyway flyway(DataSource source) {
            return Flyway.configure().dataSource(source).target("18").load();
        }
        @Bean SqlSessionFactory sqlSessionFactory(DataSource source, Flyway flyway) throws Exception {
            MybatisConfiguration configuration = new MybatisConfiguration();
            configuration.setMapUnderscoreToCamelCase(true);
            MybatisSqlSessionFactoryBean factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(source);
            factory.setConfiguration(configuration);
            return factory.getObject();
        }
        @Bean PlatformTransactionManager transactionManager(DataSource source) {
            return new DataSourceTransactionManager(source);
        }
        @Bean JdbcTemplate jdbcTemplate(DataSource source) { return new JdbcTemplate(source); }
        @Bean WorkoutExerciseCandidateLoader loader(ExerciseMapper exercises, ExerciseEquipmentMapper links,
                EquipmentMapper equipment, ExerciseMuscleMapper muscles, MuscleGroupMapper groups) {
            // 此历史迁移夹具尚未创建 V29 偏好表。
            return new WorkoutExerciseCandidateLoader(exercises, links, equipment, muscles, groups,
                    new WorkoutExerciseEligibilityEvaluator(JsonMapper.builder().build()),
                    org.mockito.Mockito.mock(AvoidedExerciseService.class));
        }
    }
}
