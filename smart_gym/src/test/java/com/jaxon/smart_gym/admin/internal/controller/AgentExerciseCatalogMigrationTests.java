package com.jaxon.smart_gym.admin.internal.controller;

import static org.junit.jupiter.api.Assertions.*;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

@Testcontainers
class AgentExerciseCatalogMigrationTests {
    @Container static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName("exercise_migration_test").withCommand("--skip-log-bin");

    @Test void upgradePreservesAnExistingSameNameExerciseAndOnlyApprovesNewRows() {
        var source = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        var jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).target("35").load().migrate();
        jdbc.update("""
                INSERT INTO exercise(name,english_name,instructions,difficulty,status,agent_plan_eligible)
                VALUES ('徒手深蹲','Custom Variant','已有自定义资料','ADVANCED','INACTIVE',0)
                """);
        long existing = jdbc.queryForObject("SELECT id FROM exercise WHERE name='徒手深蹲'", Long.class);
        Flyway.configure().dataSource(source).load().migrate();
        assertEquals("36", jdbc.queryForObject("SELECT version FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1", String.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM exercise WHERE name='徒手深蹲'", Integer.class));
        assertEquals("已有自定义资料", jdbc.queryForObject("SELECT instructions FROM exercise WHERE id=?", String.class, existing));
        assertEquals("INACTIVE", jdbc.queryForObject("SELECT status FROM exercise WHERE id=?", String.class, existing));
        assertEquals(0, jdbc.queryForObject("SELECT agent_plan_eligible FROM exercise WHERE id=?", Integer.class, existing));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM exercise_equipment WHERE exercise_id=?", Integer.class, existing));
        assertEquals(4, jdbc.queryForObject("""
                SELECT COUNT(*) FROM exercise WHERE name IN ('反向弓步蹲','站姿提踵','鸟狗式','死虫式')
                  AND status='ACTIVE' AND agent_plan_eligible=1
                """, Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT agent_plan_eligible FROM exercise WHERE name='平板支撑'", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT agent_plan_eligible FROM exercise WHERE name='哑铃卧推'", Integer.class));
        // 没有 PRIMARY 关系或显式徒手声明的条目不应混入这次新增候选。
        assertEquals(0, jdbc.queryForObject("""
                SELECT COUNT(*) FROM exercise e WHERE e.name IN ('反向弓步蹲','站姿提踵','鸟狗式','死虫式')
                AND (NOT EXISTS(SELECT 1 FROM exercise_muscle em WHERE em.exercise_id=e.id AND em.muscle_role='PRIMARY')
                  OR NOT EXISTS(SELECT 1 FROM exercise_equipment ee JOIN equipment q ON q.id=ee.equipment_id
                                WHERE ee.exercise_id=e.id AND ee.required=1 AND q.category='BODYWEIGHT'))
                """, Integer.class));
    }
}
