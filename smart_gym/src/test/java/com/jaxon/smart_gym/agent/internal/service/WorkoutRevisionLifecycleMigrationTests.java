package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

/** 先构造真实 V32 旧数据，再升级；不连接开发数据库。 */
@Testcontainers(disabledWithoutDocker = true)
class WorkoutRevisionLifecycleMigrationTests {
    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName("revision_upgrade_test");

    @Test
    void upgradeLinksOnlyTrustedRevisionsAndRetainsOldSessionsAndPlans() {
        var source = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        Flyway.configure().dataSource(source).target("32").load().migrate();
        var jdbc = new JdbcTemplate(source);
        jdbc.update("INSERT INTO sys_user(id,account,password_hash,display_name) VALUES (1,'upgrade1','x','一'),(2,'upgrade2','x','二')");
        jdbc.update("INSERT INTO agent_conversation(id,user_id,title) VALUES ('conv-upgrade',1,'迁移测试')");
        for (long id = 101; id <= 118; id++) {
            jdbc.update("INSERT INTO workout_plan(id,user_id,name,status) VALUES (?,?,'同名计划',?)",
                    id, id == 110 ? 2 : 1, id == 105 ? "ACTIVE" : "DRAFT");
        }
        // 两次旧式修订：原稿 -> 修订稿 -> 最新稿。
        revision(jdbc, 102, 101, "CONFIRMED");
        revision(jdbc, 103, 102, "CONFIRMED");
        // 无修订元数据的同名 104 不应被归并。
        revision(jdbc, 106, 105, "CONFIRMED"); // ACTIVE 来源必须继续可用，待用户激活新版。
        revision(jdbc, 108, 107, "CONFIRMED"); // DRAFT 来源但已有训练记录。
        jdbc.update("INSERT INTO workout_plan_day(id,plan_id,day_no,day_of_week,title) VALUES (207,107,1,3,'训练日')");
        jdbc.update("INSERT INTO workout_session(id,user_id,plan_id,plan_day_id,started_at,status) VALUES (307,1,107,207,'2026-11-20 10:00:00','COMPLETED')");
        revision(jdbc, 109, 110, "CONFIRMED"); // 跨用户来源不可信。
        revision(jdbc, 111, 101, "WAITING_CONFIRMATION"); // 未确认 Run 不可信。
        revision(jdbc, 112, 112, "CONFIRMED"); // 自引用不可信。
        revision(jdbc, 113, 99999, "CONFIRMED"); // 来源不存在。
        // 字符串数字也不能成为服务端结构化整数引用。
        jdbc.update("INSERT INTO agent_run(id,conversation_id,user_id,status,draft_json) VALUES ('run-114','conv-upgrade',1,'CONFIRMED',?)",
                "{\"revision\":{\"basePlanId\":\"101\"}}");
        jdbc.update("UPDATE workout_plan SET confirmed_run_id='run-114' WHERE id=114");

        // 旧流程已经手动激活修订版：来源草稿/暂停版应直接进入历史。
        revision(jdbc, 116, 115, "CONFIRMED");
        revision(jdbc, 118, 117, "CONFIRMED");
        jdbc.update("UPDATE workout_plan SET status='ACTIVE' WHERE id IN (116,118)");
        jdbc.update("UPDATE workout_plan SET status='PAUSED' WHERE id=117");

        Flyway.configure().dataSource(source).load().migrate();
        assertEquals("33", jdbc.queryForObject("SELECT version FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1", String.class));
        assertEquals(18, jdbc.queryForObject("SELECT COUNT(*) FROM workout_plan", Integer.class));
        assertEquals(102L, number(jdbc,101,"superseded_by_plan_id"));
        assertEquals(103L, number(jdbc,102,"superseded_by_plan_id"));
        assertNull(number(jdbc,103,"superseded_by_plan_id"));
        assertEquals(101L, number(jdbc,103,"revision_root_plan_id"));
        assertEquals(102L, number(jdbc,103,"revision_parent_plan_id"));
        assertNull(number(jdbc,104,"superseded_by_plan_id"));
        assertEquals(104L, number(jdbc,104,"revision_root_plan_id"));
        assertNull(number(jdbc,105,"superseded_by_plan_id"));
        assertNotNull(jdbc.queryForObject("SELECT first_activated_at FROM workout_plan WHERE id=105", java.sql.Timestamp.class));
        assertEquals(105L, number(jdbc,106,"revision_parent_plan_id"));
        assertNull(number(jdbc,107,"superseded_by_plan_id"));
        assertEquals("2026-11-20 10:00:00.0", jdbc.queryForObject("SELECT first_activated_at FROM workout_plan WHERE id=107", java.sql.Timestamp.class).toString());
        assertEquals(207L, jdbc.queryForObject("SELECT plan_day_id FROM workout_session WHERE id=307", Long.class));
        for (long id : new long[]{109,110,111,112,113,114}) {
            assertNull(number(jdbc,id,"revision_parent_plan_id"));
            assertEquals(id, number(jdbc,id,"revision_root_plan_id"));
        }
        assertEquals(116L, number(jdbc,115,"superseded_by_plan_id"));
        assertEquals(118L, number(jdbc,117,"superseded_by_plan_id"));
        assertNull(number(jdbc,116,"superseded_by_plan_id"));
        assertNull(number(jdbc,118,"superseded_by_plan_id"));
        assertEquals("ACTIVE", jdbc.queryForObject("SELECT status FROM workout_plan WHERE id=116", String.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM workout_plan_revision_history", Integer.class));
    }

    private static void revision(JdbcTemplate jdbc, long result, long base, String status) {
        String run = "run-" + result;
        jdbc.update("INSERT INTO agent_run(id,conversation_id,user_id,status,draft_json) VALUES (?,'conv-upgrade',1,?,?)",
                run, status, "{\"revision\":{\"basePlanId\":" + base + "}}");
        jdbc.update("UPDATE workout_plan SET confirmed_run_id=? WHERE id=?", run, result);
    }

    private static Long number(JdbcTemplate jdbc, long id, String column) {
        // column 为本测试内固定常量。
        return jdbc.queryForObject("SELECT " + column + " FROM workout_plan WHERE id=?", Long.class, id);
    }
}
