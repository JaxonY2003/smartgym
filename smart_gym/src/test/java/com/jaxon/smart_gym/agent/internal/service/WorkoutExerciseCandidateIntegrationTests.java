package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDate;
import java.util.List;

import javax.sql.DataSource;

import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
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
import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;
import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext.EquipmentSnapshot;
import com.jaxon.smart_gym.agent.internal.model.WorkoutCandidateSelection;
import com.jaxon.smart_gym.agent.internal.model.WorkoutCandidateSelection.Status;
import com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseCandidate;
import com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseRecheckResult;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements.EquipmentScope;
import com.jaxon.smart_gym.profile.internal.service.AvoidedExerciseService;
import com.jaxon.smart_gym.training.internal.mapper.EquipmentMapper;
import com.jaxon.smart_gym.training.internal.mapper.ExerciseEquipmentMapper;
import com.jaxon.smart_gym.training.internal.mapper.ExerciseMapper;
import com.jaxon.smart_gym.training.internal.mapper.ExerciseMuscleMapper;
import com.jaxon.smart_gym.training.internal.mapper.MuscleGroupMapper;

import tools.jackson.databind.json.JsonMapper;

/** 隔离的临时 MySQL；不加载应用配置、不读取开发库凭据、不改变开发库。 */
@Testcontainers(disabledWithoutDocker = true)
@SpringJUnitConfig(WorkoutExerciseCandidateIntegrationTests.TestConfiguration.class)
class WorkoutExerciseCandidateIntegrationTests {

    private static final long BODYWEIGHT = 93001L;
    private static final long DUMBBELL = 93002L;
    private static final long BENCH = 93003L;
    private static final long MUSCLE = 93001L;
    private static final long LEGACY = 93000L;
    private static final long PUSHUP = 93001L;
    private static final long PAIR_PRESS = 93002L;
    private static final long UNREVIEWED = 93003L;
    private static final long INACTIVE = 93004L;
    private static final long EXTRA_START = 93100L;
    private static final long EXTRA_END = 93140L;

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName("workout_candidate_test");

    @Autowired
    private WorkoutExerciseCandidateLoader loader;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM exercise_equipment WHERE exercise_id BETWEEN ? AND ?", PUSHUP, EXTRA_END);
        jdbc.update("DELETE FROM exercise_muscle WHERE exercise_id BETWEEN ? AND ?", PUSHUP, EXTRA_END);
        jdbc.update("DELETE FROM exercise WHERE id BETWEEN ? AND ?", PUSHUP, EXTRA_END);
        jdbc.update("UPDATE equipment SET status = 'ACTIVE' WHERE id BETWEEN ? AND ?", BODYWEIGHT, BENCH);
        jdbc.update("UPDATE muscle_group SET status = 'ACTIVE' WHERE id = ?", MUSCLE);
        for (long id : List.of(PUSHUP, PAIR_PRESS, UNREVIEWED, INACTIVE)) {
            jdbc.update("""
                    INSERT INTO exercise (id, name, difficulty, default_rest_seconds,
                        contraindications_json, status, agent_plan_eligible)
                    VALUES (?, ?, 'BEGINNER', 90, JSON_ARRAY(), ?, ?)
                    """, id, "候选测试动作" + id, id == INACTIVE ? "INACTIVE" : "ACTIVE", id != UNREVIEWED);
            jdbc.update("""
                    INSERT INTO exercise_muscle (exercise_id, muscle_group_id, muscle_role)
                    VALUES (?, ?, 'PRIMARY')
                    """, id, MUSCLE);
            jdbc.update("""
                    INSERT INTO exercise_equipment (exercise_id, equipment_id, required, required_quantity)
                    VALUES (?, ?, TRUE, ?)
                    """, id, id == PAIR_PRESS ? DUMBBELL : BODYWEIGHT, id == PAIR_PRESS ? 2 : null);
        }
    }

    @Test
    void migrationPreservesUnknownQuantitiesAndDoesNotApproveExistingActions() {
        assertEquals(0, jdbc.queryForObject("SELECT agent_plan_eligible FROM exercise WHERE id = ?", Integer.class, LEGACY));
        assertNull(jdbc.queryForObject("SELECT required_quantity FROM exercise_equipment WHERE exercise_id = ?",
                Integer.class, LEGACY));
        assertNull(jdbc.queryForObject("""
                SELECT COLUMN_DEFAULT FROM information_schema.columns
                WHERE table_schema = DATABASE() AND table_name = 'exercise_equipment'
                  AND column_name = 'required_quantity'
                """, String.class));
        assertEquals("YES", jdbc.queryForObject("""
                SELECT IS_NULLABLE FROM information_schema.columns
                WHERE table_schema = DATABASE() AND table_name = 'exercise_equipment'
                  AND column_name = 'required_quantity'
                """, String.class));
        assertEquals("17", jdbc.queryForObject("""
                SELECT version FROM flyway_schema_history WHERE success = TRUE ORDER BY installed_rank DESC LIMIT 1
                """, String.class));
    }

    @Test
    void realMapperOnlyLoadsActiveReviewedActionsAndUsesTransactionalService() {
        assertTrue(AopUtils.isAopProxy(loader));
        var result = load(true, List.of(new EquipmentSnapshot(DUMBBELL, "哑铃", 2)), EquipmentScope.PROFILE);
        assertEquals(Status.READY, result.status());
        assertEquals(List.of(PUSHUP, PAIR_PRESS), ids(result.candidates()));
        assertTrue(result.excluded().isEmpty());
        var pair = result.candidates().get(1);
        assertEquals(2, pair.requiredEquipment().getFirst().requiredQuantity());
        assertEquals(List.of("测试肌群"), pair.primaryMuscles());
    }

    @Test
    void oneDumbbellCannotSatisfyTwoAndMissingBenchIsAlsoRejected() {
        var insufficient = load(true, List.of(new EquipmentSnapshot(DUMBBELL, "哑铃", 1)), EquipmentScope.PROFILE);
        assertEquals(List.of(PUSHUP), ids(insufficient.candidates()));
        assertEquals(PAIR_PRESS, insufficient.excluded().getFirst().exerciseId());
        jdbc.update("""
                INSERT INTO exercise_equipment (exercise_id, equipment_id, required, required_quantity)
                VALUES (?, ?, TRUE, 1)
                """, PAIR_PRESS, BENCH);
        var missingBench = load(true, List.of(new EquipmentSnapshot(DUMBBELL, "哑铃", 2)), EquipmentScope.PROFILE);
        assertEquals(List.of(PUSHUP), ids(missingBench.candidates()));
        var complete = load(true, List.of(new EquipmentSnapshot(DUMBBELL, "哑铃", 2),
                new EquipmentSnapshot(BENCH, "训练凳", 1)), EquipmentScope.PROFILE);
        assertEquals(List.of(PUSHUP, PAIR_PRESS), ids(complete.candidates()));
    }

    @Test
    void explicitBodyweightWorksWithoutConfiguredProfile() {
        assertEquals(Status.NEEDS_CLARIFICATION, load(false, List.of(), EquipmentScope.PROFILE).status());
        var result = load(false, List.of(), EquipmentScope.BODYWEIGHT_ONLY);
        assertEquals(List.of(PUSHUP), ids(result.candidates()));
        assertTrue(result.candidates().getFirst().requiredEquipment().isEmpty());
    }

    @Test
    void unavailableCatalogAndUnknownRequiredQuantityAreRejected() {
        jdbc.update("UPDATE exercise_equipment SET required_quantity = NULL WHERE exercise_id = ?", PAIR_PRESS);
        var noQuantity = load(true, List.of(new EquipmentSnapshot(DUMBBELL, "哑铃", 2)), EquipmentScope.PROFILE);
        assertEquals(List.of(PUSHUP), ids(noQuantity.candidates()));
        assertTrue(noQuantity.excluded().getFirst().reason().contains("数量尚未维护"));
        jdbc.update("UPDATE exercise_equipment SET required_quantity = 2 WHERE exercise_id = ?", PAIR_PRESS);
        jdbc.update("UPDATE equipment SET status = 'INACTIVE' WHERE id = ?", DUMBBELL);
        assertEquals(List.of(PUSHUP), ids(load(true, List.of(new EquipmentSnapshot(DUMBBELL, "哑铃", 2)),
                EquipmentScope.PROFILE).candidates()));
    }

    @Test
    void missingEquipmentLinksAndInvalidJsonShapeHaveExplicitExclusionReasons() {
        jdbc.update("DELETE FROM exercise_equipment WHERE exercise_id = ?", PUSHUP);
        jdbc.update("UPDATE exercise SET contraindications_json = JSON_OBJECT('note', 'unknown') WHERE id = ?", PAIR_PRESS);
        var result = load(true, List.of(new EquipmentSnapshot(DUMBBELL, "哑铃", 2)), EquipmentScope.PROFILE);
        assertEquals(Status.NO_CANDIDATES, result.status());
        assertEquals(List.of("EQUIPMENT_NOT_USABLE", "CONTRAINDICATION_DATA_INVALID"),
                result.excluded().stream().map(item -> item.reasonCode()).toList());
    }

    @Test
    void explicitIdRecheckRequiresAnExistingSpringTransaction() {
        assertTrue(AopUtils.isAopProxy(loader));
        assertThrows(IllegalTransactionStateException.class, () -> loader.recheckByIds(
                context(true, List.of()),
                WorkoutExerciseCandidateLoaderTests.requirements(EquipmentScope.PROFILE),
                List.of(PUSHUP)));
    }

    @Test
    void realIdQueryIncludesInactiveUnreviewedAndMissingActionsAsRejections() {
        var result = recheck(true, List.of(), EquipmentScope.PROFILE,
                List.of(PUSHUP, UNREVIEWED, INACTIVE, 93999L));
        assertEquals(WorkoutExerciseRecheckResult.Status.EXERCISES_REJECTED, result.status());
        assertFalse(result.allEligible());
        assertEquals(List.of(PUSHUP), ids(result.candidates()));
        assertEquals(List.of(UNREVIEWED, INACTIVE, 93999L),
                result.excluded().stream().map(item -> item.exerciseId()).toList());
        assertEquals(List.of("AGENT_PLAN_NOT_ELIGIBLE", "EXERCISE_INACTIVE", "EXERCISE_NOT_FOUND"),
                result.excluded().stream().map(item -> item.reasonCode()).toList());
    }

    @Test
    void realIdQueryChecksMoreThanFortyActionsWithoutGenerationTruncation() {
        List<Long> requested = new java.util.ArrayList<>();
        for (long id = EXTRA_START; id <= EXTRA_END; id++) {
            jdbc.update("""
                    INSERT INTO exercise (id, name, difficulty, default_rest_seconds,
                        contraindications_json, status, agent_plan_eligible)
                    VALUES (?, ?, 'BEGINNER', 90, JSON_ARRAY(), 'ACTIVE', TRUE)
                    """, id, "超过候选上限的虚构动作" + id);
            jdbc.update("""
                    INSERT INTO exercise_muscle (exercise_id, muscle_group_id, muscle_role)
                    VALUES (?, ?, 'PRIMARY')
                    """, id, MUSCLE);
            jdbc.update("""
                    INSERT INTO exercise_equipment (exercise_id, equipment_id, required, required_quantity)
                    VALUES (?, ?, TRUE, NULL)
                    """, id, BODYWEIGHT);
            requested.add(id);
        }

        var generated = load(true, List.of(), EquipmentScope.PROFILE);
        assertEquals(40, generated.candidates().size());
        assertFalse(ids(generated.candidates()).contains(EXTRA_END));

        var result = recheck(true, List.of(), EquipmentScope.PROFILE, requested);
        assertTrue(result.allEligible());
        assertEquals(requested, ids(result.candidates()));
        assertEquals(41, result.candidates().size());
        assertTrue(result.excluded().isEmpty());
    }

    @Test
    void recheckReadsChangedDifficultyEquipmentRequirementsAndPrimaryMuscle() {
        var stock = List.of(new EquipmentSnapshot(DUMBBELL, "虚构哑铃", 2));
        assertTrue(recheck(true, stock, EquipmentScope.PROFILE, List.of(PAIR_PRESS)).allEligible());

        jdbc.update("UPDATE exercise SET difficulty = 'ADVANCED' WHERE id = ?", PAIR_PRESS);
        assertEquals("DIFFICULTY_NOT_ALLOWED", recheck(true, stock, EquipmentScope.PROFILE,
                List.of(PAIR_PRESS)).excluded().getFirst().reasonCode());

        jdbc.update("UPDATE exercise SET difficulty = 'BEGINNER' WHERE id = ?", PAIR_PRESS);
        jdbc.update("UPDATE exercise_equipment SET required_quantity = 3 WHERE exercise_id = ?", PAIR_PRESS);
        assertEquals("EQUIPMENT_NOT_USABLE", recheck(true, stock, EquipmentScope.PROFILE,
                List.of(PAIR_PRESS)).excluded().getFirst().reasonCode());

        jdbc.update("UPDATE exercise_equipment SET required_quantity = 2 WHERE exercise_id = ?", PAIR_PRESS);
        jdbc.update("UPDATE muscle_group SET status = 'INACTIVE' WHERE id = ?", MUSCLE);
        assertEquals("PRIMARY_MUSCLE_MISSING", recheck(true, stock, EquipmentScope.PROFILE,
                List.of(PAIR_PRESS)).excluded().getFirst().reasonCode());
    }

    @Test
    void recheckUsesCallerTransactionAndDirectoryWritesRollBackWithIt() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.update("UPDATE exercise SET agent_plan_eligible = FALSE WHERE id = ?", PUSHUP);
            var result = loader.recheckByIds(context(true, List.of()),
                    WorkoutExerciseCandidateLoaderTests.requirements(EquipmentScope.PROFILE),
                    List.of(PUSHUP));
            assertEquals("AGENT_PLAN_NOT_ELIGIBLE", result.excluded().getFirst().reasonCode());
            status.setRollbackOnly();
        });

        assertEquals(1, jdbc.queryForObject(
                "SELECT agent_plan_eligible FROM exercise WHERE id = ?", Integer.class, PUSHUP));
        assertTrue(recheck(true, List.of(), EquipmentScope.PROFILE, List.of(PUSHUP)).allEligible());
    }

    @Test
    void realRecheckKeepsBodyweightScopeAndReportsContextFailuresForAllIds() {
        var blocked = recheck(false, List.of(), EquipmentScope.PROFILE, List.of(PUSHUP, PAIR_PRESS));
        assertEquals(WorkoutExerciseRecheckResult.Status.CONTEXT_NOT_READY, blocked.status());
        assertEquals(List.of(PUSHUP, PAIR_PRESS),
                blocked.excluded().stream().map(item -> item.exerciseId()).toList());
        assertTrue(blocked.candidates().isEmpty());

        var bodyweight = recheck(false, List.of(), EquipmentScope.BODYWEIGHT_ONLY,
                List.of(PUSHUP, PAIR_PRESS));
        assertEquals(List.of(PUSHUP), ids(bodyweight.candidates()));
        assertEquals("EQUIPMENT_NOT_USABLE", bodyweight.excluded().getFirst().reasonCode());
        assertFalse(bodyweight.allEligible());
    }

    private WorkoutExerciseRecheckResult recheck(boolean configured, List<EquipmentSnapshot> stock,
            EquipmentScope scope, List<Long> requested) {
        return new TransactionTemplate(transactionManager).execute(status -> loader.recheckByIds(
                context(configured, stock), WorkoutExerciseCandidateLoaderTests.requirements(scope), requested));
    }

    private HealthCoachContext context(boolean configured, List<EquipmentSnapshot> stock) {
        return new HealthCoachContext(1L, LocalDate.of(2026, 11, 11), "Asia/Shanghai", null, null, null, null,
                "BEGINNER", 3, 45, List.of("MUSCLE_GAIN"), List.of(), configured, stock, List.of());
    }

    private WorkoutCandidateSelection load(
            boolean configured, List<EquipmentSnapshot> stock, EquipmentScope scope) {
        return loader.load(context(configured, stock), WorkoutExerciseCandidateLoaderTests.requirements(scope));
    }

    private List<Long> ids(List<WorkoutExerciseCandidate> candidates) {
        return candidates.stream().map(WorkoutExerciseCandidate::exerciseId).toList();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = ExerciseMapper.class)
    static class TestConfiguration {

        @Bean
        DataSource dataSource() {
            return new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        }

        @Bean(initMethod = "migrate")
        Flyway flyway(DataSource dataSource) {
            Flyway.configure().dataSource(dataSource).target("16").load().migrate();
            JdbcTemplate fixture = new JdbcTemplate(dataSource);
            fixture.update("""
                    INSERT INTO equipment (id, name, category) VALUES
                    (?, '测试徒手标记', 'BODYWEIGHT'), (?, '测试哑铃', 'FREE_WEIGHT'), (?, '测试训练凳', 'ACCESSORY')
                    """, BODYWEIGHT, DUMBBELL, BENCH);
            fixture.update("INSERT INTO muscle_group (id, code, name) VALUES (?, 'CANDIDATE_TEST', '测试肌群')", MUSCLE);
            fixture.update("INSERT INTO exercise (id, name) VALUES (?, '迁移前未审核动作')", LEGACY);
            fixture.update("INSERT INTO exercise_equipment (exercise_id, equipment_id, required) VALUES (?, ?, TRUE)",
                    LEGACY, DUMBBELL);
            // 本类固定验证 V16 -> V17 的历史兼容性和隔离动作样本。
            // V18 内置目录及实际器械数量由 InitialAgentExerciseCatalogIntegrationTests 验收。
            return Flyway.configure().dataSource(dataSource).target("17").load();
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
        WorkoutExerciseCandidateLoader candidateLoader(ExerciseMapper exercises, ExerciseEquipmentMapper equipmentLinks,
                EquipmentMapper equipment, ExerciseMuscleMapper muscleLinks, MuscleGroupMapper muscles) {
            // 此历史迁移夹具尚未创建 V29 偏好表。
            return new WorkoutExerciseCandidateLoader(exercises, equipmentLinks, equipment,
                    muscleLinks, muscles,
                    new WorkoutExerciseEligibilityEvaluator(JsonMapper.builder().build()),
                    org.mockito.Mockito.mock(AvoidedExerciseService.class));
        }
    }
}
