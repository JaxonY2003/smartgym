package com.jaxon.smart_gym.admin.internal.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import javax.sql.DataSource;

import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.validation.beanvalidation.MethodValidationPostProcessor;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.mysql.MySQLContainer;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.jaxon.smart_gym.admin.internal.repository.AdminStore;
import com.jaxon.smart_gym.admin.internal.service.AdminCatalogService;
import com.jaxon.smart_gym.admin.internal.service.AdminKnowledgeService;
import com.jaxon.smart_gym.admin.internal.service.AdminRunService;
import com.jaxon.smart_gym.admin.internal.service.AdminUserService;
import com.jaxon.smart_gym.agent.internal.mapper.WorkoutCatalogLockMapper;
import com.jaxon.smart_gym.agent.internal.service.*;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.exception.GlobalExceptionHandler;
import com.jaxon.smart_gym.common.trace.TraceIdFilter;
import com.jaxon.smart_gym.identity.internal.dto.request.LoginRequest;
import com.jaxon.smart_gym.identity.internal.dto.request.RefreshTokenRequest;
import com.jaxon.smart_gym.identity.internal.mapper.SysRefreshTokenMapper;
import com.jaxon.smart_gym.identity.internal.security.*;
import com.jaxon.smart_gym.identity.internal.service.AuthService;
import com.jaxon.smart_gym.identity.internal.service.RefreshTokenService;
import jakarta.servlet.Filter;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@SpringJUnitWebConfig(AdminIntegrationTests.Config.class)
class AdminIntegrationTests {
    private static final long ADMIN = 98701, SECOND = 98702, MEMBER = 98703;
    private static final String ROOT = "/api/v1/admin";
    private static final String ADMIN_TOKEN = "Bearer admin";
    private static final String SECOND_TOKEN = "Bearer second";
    private static final String MEMBER_TOKEN = "Bearer member";

    @Container static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName("admin_test").withCommand("--skip-log-bin");
    @Autowired JdbcTemplate jdbc;
    @Autowired WebApplicationContext context;
    @Autowired RefreshTokenService refreshTokens;
    @Autowired AuthService auth;
    @Autowired WorkoutExerciseCandidateLoader candidateLoader;
    private MockMvc mvc;

    @BeforeEach void setUp() {
        jdbc.update("""
                INSERT IGNORE INTO sys_user(id,account,password_hash,display_name) VALUES
                (98701,'qa_admin','private_hash','后台管理员'),
                (98702,'qa_second','private_hash','值班管理员'),
                (98703,'qa_member','{noop}test-pass','联调会员')
                """);
        jdbc.update("UPDATE sys_user SET status='ACTIVE' WHERE id IN (?,?,?)", ADMIN, SECOND, MEMBER);
        jdbc.update("DELETE FROM sys_user_role WHERE user_id IN (?,?,?)", ADMIN, SECOND, MEMBER);
        jdbc.update("INSERT INTO sys_user_role(user_id,role_id) SELECT ?,id FROM sys_role WHERE code='ADMIN'", ADMIN);
        jdbc.update("INSERT INTO sys_user_role(user_id,role_id) SELECT ?,id FROM sys_role WHERE code='ADMIN'", SECOND);
        jdbc.update("INSERT INTO sys_user_role(user_id,role_id) SELECT ?,id FROM sys_role WHERE code='MEMBER'", MEMBER);
        jdbc.update("DELETE FROM audit_log WHERE user_id=?", ADMIN);
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(new TraceIdFilter(),
                context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    @Test void verifiesAuthenticationAndValidatesFiltersAndChanges() throws Exception {
        mvc.perform(get(ROOT + "/users")).andExpect(status().isUnauthorized());
        mvc.perform(get(ROOT + "/users").header("Authorization", MEMBER_TOKEN)).andExpect(status().isForbidden());
        mvc.perform(get(ROOT + "/users").header("Authorization", ADMIN_TOKEN)
                .param("keyword", "联调会员").param("role", "MEMBER").param("status", "ACTIVE"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].account").value("qa_member"))
                .andExpect(jsonPath("$.data.items[0].passwordHash").doesNotExist());
        mvc.perform(get(ROOT + "/users?page=0").header("Authorization", ADMIN_TOKEN)).andExpect(status().is(422));
        mvc.perform(get(ROOT + "/users?pageSize=101").header("Authorization", ADMIN_TOKEN)).andExpect(status().is(422));
        change("/users/" + MEMBER + "/status", "{\"status\":\"DISABLED\",\"reason\":\" \"}", 422);
        change("/users/" + MEMBER + "/roles", "{\"roles\":[]}", 422);
        change("/users/" + ADMIN + "/status", "{\"status\":\"DISABLED\",\"reason\":\"验收\"}", 409);
        change("/users/" + ADMIN + "/roles", "{\"roles\":[\"MEMBER\"]}", 409);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE user_id=?", Integer.class, ADMIN));
    }

    @Test void disablesAccessRevokesRefreshAndAuditsOnlyActualChanges() throws Exception {
        var login = new LoginRequest("qa_member", "test-pass");
        var token = auth.login(login, "qa", "127.0.0.1").refreshToken();
        var raw = auth.refresh(new RefreshTokenRequest(token), "qa", "127.0.0.1").refreshToken();
        mvc.perform(get("/test/member").header("Authorization", MEMBER_TOKEN)).andExpect(status().isOk());
        String path = "/users/" + MEMBER + "/status";
        String body = "{\"status\":\"DISABLED\",\"reason\":\"合成账号验收\"}";
        change(path, body, 200);
        change(path, body, 200);
        mvc.perform(get("/test/member").header("Authorization", MEMBER_TOKEN)).andExpect(status().isForbidden());
        Assertions.assertNotNull(refreshTokens.findByRawToken(raw).getRevokedAt());
        Assertions.assertThrows(BusinessException.class, () -> auth.refresh(new RefreshTokenRequest(raw), "qa", "127.0.0.1"));
        assertEquals("ACCOUNT_DISABLED", Assertions.assertThrows(BusinessException.class,
                () -> auth.login(login, "qa", "127.0.0.1")).getCode());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE user_id=? AND action='UPDATE_USER_STATUS'", Integer.class, ADMIN));
        assertEquals("合成账号验收", jdbc.queryForObject("""
                SELECT JSON_UNQUOTE(JSON_EXTRACT(detail_json, '$.reason')) FROM audit_log
                WHERE user_id=? AND action='UPDATE_USER_STATUS'
                """, String.class, ADMIN));
    }

    @Test void removedRoleOverridesOldAdminToken() throws Exception {
        mvc.perform(get(ROOT + "/users").header("Authorization", SECOND_TOKEN)).andExpect(status().isOk());
        change("/users/" + SECOND + "/roles", "{\"roles\":[\"MEMBER\"]}", 200);
        mvc.perform(get(ROOT + "/users").header("Authorization", SECOND_TOKEN)).andExpect(status().isForbidden());
        mvc.perform(get("/test/member").header("Authorization", SECOND_TOKEN)).andExpect(status().isOk());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE user_id=? AND action='UPDATE_USER_ROLES'", Integer.class, ADMIN));
    }

    @Test void createsAllCatalogTypesAndKeepsFoodDataTogether() throws Exception {
        mvc.perform(post(ROOT + "/catalog/MUSCLES").header("Authorization", MEMBER_TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"验收肌群\",\"code\":\"QA_EXTRA\"}"))
                .andExpect(status().isForbidden());
        createCatalog("MUSCLES", "{\"name\":\"验收肌群\",\"code\":\"qa_extra\"}", 201)
                .andExpect(jsonPath("$.data.detail").value("QA_EXTRA"));
        createCatalog("MUSCLES", "{\"name\":\"另一个肌群\",\"code\":\"QA_EXTRA\"}", 409);

        createCatalog("EXERCISES", "{\"name\":\"验收单腿动作\",\"difficulty\":\"ADVANCED\"}", 201)
                .andExpect(jsonPath("$.data.status").value("ACTIVE"));
        assertEquals(0, jdbc.queryForObject("SELECT agent_plan_eligible FROM exercise WHERE name='验收单腿动作'", Integer.class));
        createCatalog("EQUIPMENT", "{\"name\":\"验收沙袋\",\"category\":\"ACCESSORY\"}", 201);
        createCatalog("EQUIPMENT", "{\"name\":\"验收沙袋\",\"category\":\"ACCESSORY\"}", 409);
        mvc.perform(get(ROOT + "/catalog/EQUIPMENT").header("Authorization", ADMIN_TOKEN).param("keyword", "验收沙袋"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].name").value("验收沙袋"));

        long allergen = jdbc.queryForObject("SELECT MIN(id) FROM allergen", Long.class);
        mvc.perform(get(ROOT + "/catalog/FOODS/allergens").header("Authorization", ADMIN_TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].id").value(allergen));
        String food = """
                {"name":"验收食物","nutrition":{"calories":120,"proteinG":4.5,"carbohydrateG":20,"fatG":2,"allergenIds":[%d]}}
                """;
        createCatalog("FOODS", food.formatted(Long.MAX_VALUE), 422);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM food WHERE name='验收食物'", Integer.class));
        createCatalog("FOODS", food.formatted(allergen), 201)
                .andExpect(jsonPath("$.data.detail").value("ADMIN_MANUAL"));
        assertEquals(1, jdbc.queryForObject("""
                SELECT COUNT(*) FROM food f JOIN food_nutrition n ON n.food_id=f.id
                JOIN food_allergen a ON a.food_id=f.id
                WHERE f.name='验收食物' AND n.serving_amount=100 AND n.serving_unit='g'
                    AND n.calories=120 AND n.protein_g=4.5 AND a.allergen_id=?
                """, Integer.class, allergen));
        assertEquals(4, jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE user_id=? AND action='CREATE_CATALOG_ITEM'", Integer.class, ADMIN));
    }

    private ResultActions createCatalog(String catalog, String body, int code) throws Exception {
        return mvc.perform(post(ROOT + "/catalog/" + catalog).header("Authorization", ADMIN_TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().is(code));
    }

    @Test void maintainsEquipmentAndAuditsTheChange() throws Exception {
        jdbc.update("INSERT IGNORE INTO equipment(id,name,category,status) VALUES (98710,'验收哑铃','FREE_WEIGHT','ACTIVE')");
        change("/catalog/EQUIPMENT/98710/status", "{\"status\":\"MAINTENANCE\",\"reason\":\"合成器械验收\"}", 200);
        mvc.perform(get(ROOT + "/catalog/EQUIPMENT").param("keyword", "验收哑铃").param("status", "MAINTENANCE")
                .header("Authorization", ADMIN_TOKEN)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].id").value(98710));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE user_id=? AND action='UPDATE_CATALOG_STATUS'", Integer.class, ADMIN));
    }

    @Test void runDetailAndToolsExcludeStoredPayloads() throws Exception {
        jdbc.update("INSERT INTO agent_conversation(id,user_id,title) VALUES ('qa-admin-conv',?,'private title')", MEMBER);
        jdbc.update("""
                INSERT INTO agent_run(id,conversation_id,user_id,status,draft_json,error_message,prompt_version_id)
                VALUES ('qa-admin-run','qa-admin-conv',?,'FAILED',JSON_OBJECT('secret','private-draft'),'private-error',
                    (SELECT id FROM prompt_version WHERE prompt_name='intent-classifier' AND version='v1')),
                    ('qa-admin-legacy-run','qa-admin-conv',?,'FAILED',NULL,NULL,NULL)
                """, MEMBER, MEMBER);
        jdbc.update("""
                INSERT INTO agent_step(run_id,step_no,node,status,input_json)
                VALUES ('qa-admin-run',1,'ANSWER','FAILED',JSON_OBJECT('secret','private-step'))
                """);
        jdbc.update("""
                INSERT INTO agent_tool_call(run_id,tool_call_id,tool_name,status,response_json)
                VALUES ('qa-admin-run','qa-call','workoutHistory','FAILED',JSON_OBJECT('secret','private-tool'))
                """);
        mvc.perform(get(ROOT + "/agent/runs/qa-admin-run").header("Authorization", ADMIN_TOKEN)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.run.status").value("FAILED"))
                .andExpect(jsonPath("$.data.promptVersion.name").value("intent-classifier"))
                .andExpect(jsonPath("$.data.promptVersion.version").value("v1"))
                .andExpect(jsonPath("$.data.promptVersion.contentSha256").doesNotExist())
                .andExpect(jsonPath("$.data.run.draftJson").doesNotExist()).andExpect(jsonPath("$.data.run.errorMessage").doesNotExist())
                .andExpect(jsonPath("$.data.steps[0].node").value("ANSWER")).andExpect(jsonPath("$.data.steps[0].inputJson").doesNotExist());
        mvc.perform(get(ROOT + "/agent/runs/qa-admin-legacy-run").header("Authorization", ADMIN_TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.promptVersion").doesNotExist());
        mvc.perform(get(ROOT + "/agent/tool-calls?runId=qa-admin-run").header("Authorization", ADMIN_TOKEN)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].toolName").value("workoutHistory"))
                .andExpect(jsonPath("$.data.items[0].responseJson").doesNotExist());
    }

    @Test void archivesAndRestoresTheSameSummaryUsedInAgentRetrieval() throws Exception {
        long id = jdbc.queryForObject("SELECT id FROM knowledge_document WHERE title='运动前热身和运动后放松'", Long.class);
        String path = "/knowledge/documents/" + id + "/status";
        String search = ROOT + "/knowledge/search";
        mvc.perform(get(search).param("q", "训练前怎么热身").header("Authorization", ADMIN_TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].source.documentId").value(id));
        change(path, "{\"status\":\"ARCHIVED\",\"reason\":\"暂时下架\"}", 200);
        mvc.perform(get(search).param("q", "训练前怎么热身").header("Authorization", ADMIN_TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        change(path, "{\"status\":\"PUBLISHED\",\"reason\":\"复核通过\"}", 200);
        mvc.perform(get(search).param("q", "训练前怎么热身").header("Authorization", ADMIN_TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].source.documentId").value(id));
    }

    @Test void createsPublicKnowledgeSourceAndUsesItInDraft() throws Exception {
        String path = ROOT + "/knowledge/sources";
        String url = "https://example.com/guides/training";
        String body = """
                {"sourceName":"  验收知识来源  ","sourceUrl":"  %s  "}
                """.formatted(url);
        mvc.perform(post(path).header("Authorization", MEMBER_TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        for (String invalidUrl : List.of("/relative", "javascript:alert(1)", "https://user@example.com/path")) {
            mvc.perform(post(path).header("Authorization", ADMIN_TOKEN).contentType(MediaType.APPLICATION_JSON)
                    .content(body.replace(url, invalidUrl))).andExpect(status().is(422));
        }
        mvc.perform(post(path).header("Authorization", ADMIN_TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").isNumber())
                .andExpect(jsonPath("$.data.sourceName").value("验收知识来源"))
                .andExpect(jsonPath("$.data.sourceUrl").value(url));
        long id = jdbc.queryForObject("SELECT id FROM knowledge_source WHERE source_type='PUBLIC_WEB' AND source_url=?",
                Long.class, url);
        mvc.perform(post(path).header("Authorization", ADMIN_TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("KNOWLEDGE_SOURCE_DUPLICATE"));
        assertEquals(1, jdbc.queryForObject("""
                SELECT COUNT(*) FROM audit_log
                WHERE user_id=? AND action='CREATE_KNOWLEDGE_SOURCE' AND resource_type='KNOWLEDGE_SOURCE' AND resource_id=?
                """, Integer.class, ADMIN, Long.toString(id)));
        mvc.perform(get(path).header("Authorization", ADMIN_TOKEN)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.id == " + id + ")].sourceName").isNotEmpty());
        mvc.perform(post(ROOT + "/knowledge/documents").header("Authorization", ADMIN_TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"sourceId":%d,"title":"新增来源验收草稿","documentType":"TRAINING","version":"v1",
                         "markdown":"# 验收标题\\n\\n这是一段用于验收的正文。"}
                        """.formatted(id))).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.sourceUrl").value(url))
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.chunkCount").value(1));
    }

    @Test void createsReviewsAndRevokesExerciseCandidatesThroughAdminApi() throws Exception {
        String body = fullExercise("验收完整徒手动作");
        mvc.perform(post(ROOT + "/exercises").header("Authorization", MEMBER_TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        mvc.perform(post(ROOT + "/exercises").header("Authorization", ADMIN_TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.agentPlanEligible").value(false))
                .andExpect(jsonPath("$.data.reviewReady").value(true))
                .andExpect(jsonPath("$.data.reviewStatus").value("READY_FOR_REVIEW"))
                .andExpect(jsonPath("$.data.muscles[0].muscleRole").value("PRIMARY"));
        long id = exerciseId("验收完整徒手动作");
        assertFalse(bodyweightCandidates().contains(id));
        reviewExercise(id, true, 200).andExpect(jsonPath("$.data.reviewStatus").value("ELIGIBLE"));
        assertTrue(bodyweightCandidates().contains(id));
        mvc.perform(get(ROOT + "/catalog/EXERCISES").param("keyword", "验收完整徒手动作")
                .header("Authorization", ADMIN_TOKEN)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].agentPlanEligible").value(true));
        mvc.perform(get(ROOT + "/exercises/" + id)).andExpect(status().isUnauthorized());
        mvc.perform(get(ROOT + "/exercises/" + id).header("Authorization", MEMBER_TOKEN))
                .andExpect(status().isForbidden());
        mvc.perform(put(ROOT + "/exercises/" + id).header("Authorization", MEMBER_TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        mvc.perform(put(ROOT + "/exercises/" + id + "/agent-eligibility").header("Authorization", MEMBER_TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content("{\"eligible\":false,\"reason\":\"验收\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(put(ROOT + "/exercises/" + id).header("Authorization", ADMIN_TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content(body.replace("验收执行说明", "更新后的执行说明")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.agentPlanEligible").value(false));
        assertFalse(bodyweightCandidates().contains(id));
        reviewExercise(id, true, 200);
        reviewExercise(id, false, 200);
        assertFalse(bodyweightCandidates().contains(id));
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE resource_id=? AND action='REVIEW_EXERCISE_AGENT_ELIGIBILITY'",
                Integer.class, Long.toString(id)));
    }

    @Test void explainsAndRejectsIncompleteExerciseReviewsWithoutChangingEligibility() throws Exception {
        createCatalog("EXERCISES", "{\"name\":\"验收未完善动作\",\"difficulty\":\"BEGINNER\"}", 201);
        long id = exerciseId("验收未完善动作");
        mvc.perform(get(ROOT + "/exercises/" + id).header("Authorization", ADMIN_TOKEN)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewStatus").value("INCOMPLETE"))
                .andExpect(jsonPath("$.data.reviewIssues[0].code").value("PRIMARY_MUSCLE_MISSING"));
        reviewExercise(id, true, 422).andExpect(jsonPath("$.code").value("EXERCISE_REVIEW_NOT_READY"));
        assertEquals(0, jdbc.queryForObject("SELECT agent_plan_eligible FROM exercise WHERE id=?", Integer.class, id));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE resource_id=? AND action='REVIEW_EXERCISE_AGENT_ELIGIBILITY'",
                Integer.class, Long.toString(id)));
        String body = fullExercise("验收未完善动作").replace("PRIMARY", "SECONDARY");
        mvc.perform(put(ROOT + "/exercises/" + id).header("Authorization", ADMIN_TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewIssues[0].code").value("PRIMARY_MUSCLE_MISSING"));
        reviewExercise(id, true, 422);
    }

    @Test void requiresPhysicalEquipmentQuantitiesAndAnExplicitContraindicationsArray() throws Exception {
        String body = fullExercise("验收哑铃资料动作");
        long dumbbell = jdbc.queryForObject("SELECT MIN(id) FROM equipment WHERE name='哑铃'", Long.class);
        body = body.replace("\"equipmentId\":" + bodyweightId(), "\"equipmentId\":" + dumbbell);
        mvc.perform(post(ROOT + "/exercises").header("Authorization", ADMIN_TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.reviewIssues[0].code").value("EQUIPMENT_NOT_USABLE"));
        long id = exerciseId("验收哑铃资料动作");
        reviewExercise(id, true, 422);
        body = body.replace("\"requiredQuantity\":null", "\"requiredQuantity\":2");
        mvc.perform(put(ROOT + "/exercises/" + id).header("Authorization", ADMIN_TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content(body.replace("\"contraindications\":[]", "\"contraindications\":null")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.reviewIssues[0].code").value("CONTRAINDICATION_DATA_INVALID"));
        reviewExercise(id, true, 422);
        mvc.perform(put(ROOT + "/exercises/" + id).header("Authorization", ADMIN_TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewReady").value(true));
        reviewExercise(id, true, 200);
        // 审核通过也不能绕过用户本次徒手限制。
        assertFalse(bodyweightCandidates().contains(id));
    }

    @Test void rollsBackInvalidReferenceUpdatesAndPreservesApprovedDefinitions() throws Exception {
        String body = fullExercise("验收回滚动作");
        mvc.perform(post(ROOT + "/exercises").header("Authorization", ADMIN_TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated());
        long id = exerciseId("验收回滚动作");
        reviewExercise(id, true, 200);
        String invalid = body.replace("\"equipmentId\":" + bodyweightId(), "\"equipmentId\":9223372036854775807")
                .replace("验收回滚动作", "不应保存的动作名称");
        mvc.perform(put(ROOT + "/exercises/" + id).header("Authorization", ADMIN_TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content(invalid)).andExpect(status().is(422));
        assertEquals("验收回滚动作", jdbc.queryForObject("SELECT name FROM exercise WHERE id=?", String.class, id));
        assertEquals(1, jdbc.queryForObject("SELECT agent_plan_eligible FROM exercise WHERE id=?", Integer.class, id));
        assertTrue(bodyweightCandidates().contains(id));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE resource_id=? AND action='UPDATE_EXERCISE_DEFINITION'",
                Integer.class, Long.toString(id)));
        mvc.perform(post(ROOT + "/exercises").header("Authorization", ADMIN_TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isConflict());
        mvc.perform(get(ROOT + "/exercises/9223372036854775807").header("Authorization", ADMIN_TOKEN))
                .andExpect(status().isNotFound());
    }

    @Test void rejectsDuplicateAndMalformedExerciseLinks() throws Exception {
        String body = fullExercise("验收非法动作资料");
        long muscle = jdbc.queryForObject("SELECT id FROM muscle_group WHERE code='CORE'", Long.class);
        String duplicate = body.replace("\"muscleRole\":\"PRIMARY\"}]",
                "\"muscleRole\":\"PRIMARY\"},{\"muscleGroupId\":" + muscle + ",\"muscleRole\":\"SECONDARY\"}]");
        for (String invalid : List.of(duplicate, body.replace("\"requiredQuantity\":null", "\"requiredQuantity\":0"),
                body.replace("\"required\":true", "\"required\":null"), body.replace("\"difficulty\":\"BEGINNER\"", "\"difficulty\":\"UNKNOWN\""))) {
            mvc.perform(post(ROOT + "/exercises").header("Authorization", ADMIN_TOKEN)
                    .contentType(MediaType.APPLICATION_JSON).content(invalid)).andExpect(status().is(422));
        }
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM exercise WHERE name='验收非法动作资料'", Integer.class));
    }

    @Test void rejectsInactiveExerciseReviewAndAllowsRevokingIt() throws Exception {
        String body = fullExercise("验收停用动作");
        mvc.perform(post(ROOT + "/exercises").header("Authorization", ADMIN_TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated());
        long id = exerciseId("验收停用动作");
        reviewExercise(id, true, 200);
        change("/catalog/EXERCISES/" + id + "/status", "{\"status\":\"INACTIVE\",\"reason\":\"停用验收\"}", 200);
        mvc.perform(get(ROOT + "/exercises/" + id).header("Authorization", ADMIN_TOKEN)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewStatus").value("INACTIVE"));
        reviewExercise(id, true, 422);
        reviewExercise(id, false, 200);
        assertFalse(bodyweightCandidates().contains(id));
    }

    @Test void freshMigrationProvidesSeveralRealBodyweightCandidates() {
        var names = candidateLoader.load(candidateContext(), candidateRequirements()).candidates().stream()
                .map(com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseCandidate::name).toList();
        assertTrue(names.containsAll(List.of("俯卧撑", "徒手深蹲", "反向弓步蹲", "站姿提踵", "鸟狗式", "死虫式")), names.toString());
    }

    private long bodyweightId() {
        return jdbc.queryForObject("SELECT MIN(id) FROM equipment WHERE category='BODYWEIGHT' AND status='ACTIVE'", Long.class);
    }

    private long exerciseId(String name) {
        return jdbc.queryForObject("SELECT id FROM exercise WHERE name=?", Long.class, name);
    }

    private String fullExercise(String name) {
        long muscle = jdbc.queryForObject("SELECT id FROM muscle_group WHERE code='CORE'", Long.class);
        return """
                {"name":"%s","difficulty":"BEGINNER","defaultRestSeconds":60,"instructions":"验收执行说明",
                 "contraindications":[],"muscles":[{"muscleGroupId":%d,"muscleRole":"PRIMARY"}],
                 "equipment":[{"equipmentId":%d,"required":true,"requiredQuantity":null}]}
                """.formatted(name, muscle, bodyweightId());
    }

    private ResultActions reviewExercise(long id, boolean eligible, int expected) throws Exception {
        return mvc.perform(put(ROOT + "/exercises/" + id + "/agent-eligibility").header("Authorization", ADMIN_TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content("{\"eligible\":" + eligible + ",\"reason\":\"资料复核验收\"}"))
                .andExpect(status().is(expected));
    }

    private List<Long> bodyweightCandidates() {
        return candidateLoader.load(candidateContext(), candidateRequirements()).candidates().stream()
                .map(com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseCandidate::exerciseId).toList();
    }

    private com.jaxon.smart_gym.agent.internal.context.HealthCoachContext candidateContext() {
        return new com.jaxon.smart_gym.agent.internal.context.HealthCoachContext(MEMBER, java.time.LocalDate.of(2026, 11, 30),
                "Asia/Shanghai", null, null, null, null, "BEGINNER", 3, 45, List.of("GENERAL_FITNESS"),
                List.of(), true, List.of(), List.of());
    }

    private com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements candidateRequirements() {
        var start = java.time.LocalDate.of(2026, 11, 30);
        return new com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements("GENERAL_FITNESS", start, start.plusDays(6),
                1, 3, 45, List.of(), com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements.EquipmentScope.BODYWEIGHT_ONLY);
    }

    private void change(String path, String body, int expectedStatus) throws Exception {
        mvc.perform(patch(ROOT + path).header("Authorization", ADMIN_TOKEN).contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().is(expectedStatus));
    }

    @RestController
    static class MemberEndpoint {
        @GetMapping("/test/member") public String member() { return "ok"; }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = {WorkoutCatalogLockMapper.class, SysRefreshTokenMapper.class,
            com.jaxon.smart_gym.training.internal.mapper.ExerciseMapper.class})
    @Import({com.jaxon.smart_gym.media.internal.MediaConfiguration.class,
            com.jaxon.smart_gym.media.internal.MediaAssetService.class, com.jaxon.smart_gym.media.internal.ImageUploadValidator.class, AdminController.class, AdminExerciseController.class,
            com.jaxon.smart_gym.admin.internal.service.AdminExerciseService.class, WorkoutExerciseEligibilityEvaluator.class,
            WorkoutExerciseCandidateLoader.class, com.jaxon.smart_gym.profile.internal.service.AvoidedExerciseService.class,
            AdminStore.class, AdminUserService.class, AdminCatalogService.class, AdminRunService.class,
            AdminKnowledgeService.class, GlobalExceptionHandler.class, KnowledgeRetriever.class, WorkoutCatalogLockService.class,
            SecurityConfig.class, AccountAccess.class, RestAuthenticationEntryPoint.class, RestAccessDeniedHandler.class, MemberEndpoint.class, AuthService.class})
    static class Config {
        @Bean DataSource dataSource() { return new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()); }
        @Bean(initMethod = "migrate") Flyway flyway(DataSource dataSource) { return Flyway.configure().dataSource(dataSource).load(); }
        @Bean SqlSessionFactory sqlSessionFactory(DataSource dataSource, Flyway flyway) throws Exception {
            var configuration = new MybatisConfiguration();
            configuration.setMapUnderscoreToCamelCase(true);
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(dataSource);
            factory.setConfiguration(configuration);
            factory.setMapperLocations(new ClassPathResource("mapper/identity/SysRoleMapper.xml"));
            return factory.getObject();
        }
        @Bean DataSourceTransactionManager transactionManager(DataSource source) { return new DataSourceTransactionManager(source); }
        @Bean JdbcTemplate jdbcTemplate(DataSource source) { return new JdbcTemplate(source); }
        @Bean NamedParameterJdbcTemplate namedParameterJdbcTemplate(JdbcTemplate jdbc) { return new NamedParameterJdbcTemplate(jdbc); }
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
        @Bean Clock clock() { return Clock.systemUTC(); }
        @Bean RefreshTokenService refreshTokenService(SysRefreshTokenMapper mapper, Clock clock) { return new RefreshTokenService(mapper, 3600, clock); }
        @Bean JwtTokenService jwtTokenService() {
            return new JwtTokenService(parameters -> Jwt.withTokenValue("synthetic-access-token")
                    .header("alg", "HS256").subject(parameters.getClaims().getSubject()).build(), "admin-test", 3600);
        }
        @Bean static MethodValidationPostProcessor methodValidationPostProcessor() { return new MethodValidationPostProcessor(); }
        @Bean JwtDecoder jwtDecoder() {
            return token -> {
                long id = switch (token) {
                    case "admin" -> ADMIN;
                    case "second" -> SECOND;
                    case "member" -> MEMBER;
                    default -> throw new BadJwtException("Unknown test token");
                };
                return Jwt.withTokenValue(token).header("alg", "RS256").subject(Long.toString(id))
                        .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(3600))
                        .claim("roles", List.of(id == MEMBER ? "MEMBER" : "ADMIN")).build();
            };
        }
    }
}
