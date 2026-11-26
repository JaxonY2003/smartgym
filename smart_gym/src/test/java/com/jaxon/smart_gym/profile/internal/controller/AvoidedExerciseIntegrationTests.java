package com.jaxon.smart_gym.profile.internal.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import com.jaxon.smart_gym.common.exception.GlobalExceptionHandler;
import com.jaxon.smart_gym.common.trace.TraceIdFilter;
import com.jaxon.smart_gym.identity.internal.security.AccountAccess;
import com.jaxon.smart_gym.identity.internal.security.RestAccessDeniedHandler;
import com.jaxon.smart_gym.identity.internal.security.RestAuthenticationEntryPoint;
import com.jaxon.smart_gym.identity.internal.security.SecurityConfig;
import com.jaxon.smart_gym.agent.internal.service.ExercisePreferencePreviewService;
import com.jaxon.smart_gym.profile.internal.service.AvoidedExerciseService;

import jakarta.servlet.Filter;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@SpringJUnitWebConfig(AvoidedExerciseIntegrationTests.Config.class)
class AvoidedExerciseIntegrationTests {

    private static final String PATH = "/api/v1/member/preferences/avoided-exercises";
    private static final long MEMBER_A = 98001L;
    private static final long MEMBER_B = 98002L;
    private static final long EXERCISE_ID = 98101L;
    private static final String EXERCISE_NAME = "测试波比跳";
    private static final String A_TOKEN = "Bearer preference-member-a";
    private static final String B_TOKEN = "Bearer preference-member-b";

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName("avoided_exercise_test").withCommand("--skip-log-bin");

    @Autowired JdbcTemplate jdbc;
    @Autowired WebApplicationContext context;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM user_avoided_exercise WHERE user_id IN (?, ?)", MEMBER_A, MEMBER_B);
        jdbc.update("""
                INSERT INTO sys_user (id, account, password_hash, display_name)
                VALUES (?, 'avoid_test_a', 'fixture', '测试会员 A'),
                       (?, 'avoid_test_b', 'fixture', '测试会员 B')
                ON DUPLICATE KEY UPDATE status = 'ACTIVE'
                """, MEMBER_A, MEMBER_B);
        jdbc.update("""
                INSERT INTO exercise (id, name) VALUES (?, ?)
                ON DUPLICATE KEY UPDATE name = ?
                """, EXERCISE_ID, EXERCISE_NAME, EXERCISE_NAME);
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(new TraceIdFilter(), context.getBean("springSecurityFilterChain", Filter.class))
                .build();
    }

    @Test
    void resolvesOnlyUniqueExactCatalogNamesAndAsksAboutPartialMatches() {
        jdbc.update("""
                INSERT INTO exercise (id, name, english_name, status)
                VALUES (98111, '验收用杠铃深蹲', 'Preview Barbell Squat', 'ACTIVE'),
                       (98112, '验收用高脚杯深蹲', 'Preview Goblet Squat', 'ACTIVE'),
                       (98113, '验收用停用深蹲', NULL, 'INACTIVE')
                """);
        var previews = new ExercisePreferencePreviewService(jdbc);

        var exact = assertInstanceOf(ExercisePreferencePreviewService.Resolved.class,
                previews.prepare("  验收用杠铃深蹲  "));
        assertEquals(98111L, exact.exerciseId());
        assertEquals(exact, previews.prepare("preview barbell squat"));

        var partial = assertInstanceOf(ExercisePreferencePreviewService.NeedsClarification.class,
                previews.prepare("验收用"));
        assertTrue(partial.message().contains("验收用杠铃深蹲"));
        assertTrue(partial.message().contains("验收用高脚杯深蹲"));
        assertFalse(partial.message().contains("验收用停用深蹲"));
        assertInstanceOf(ExercisePreferencePreviewService.NeedsClarification.class,
                previews.prepare("验收用高脚杯"));
        var missing = assertInstanceOf(ExercisePreferencePreviewService.NeedsClarification.class,
                previews.prepare("目录中没有的动作"));
        assertTrue(missing.message().contains("没有找到"));
        assertInstanceOf(ExercisePreferencePreviewService.NeedsClarification.class, previews.prepare(null));

        jdbc.update("""
                INSERT INTO exercise (id, name, english_name, status)
                VALUES (98114, '验收用杠铃深蹲', 'Another Preview Barbell Squat', 'ACTIVE')
                """);
        assertInstanceOf(ExercisePreferencePreviewService.NeedsClarification.class,
                previews.prepare("验收用杠铃深蹲"));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM user_avoided_exercise WHERE user_id = ?",
                Long.class, MEMBER_A));
    }

    @Test
    void addsListsAndRemovesIdempotently() throws Exception {
        mvc.perform(put(PATH + "/{id}", EXERCISE_ID).header(HttpHeaders.AUTHORIZATION, A_TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("OK"));
        mvc.perform(put(PATH + "/{id}", EXERCISE_ID).header(HttpHeaders.AUTHORIZATION, A_TOKEN))
                .andExpect(status().isOk());
        assertEquals(1, preferenceCount());
        mvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, A_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].exerciseId").value(EXERCISE_ID))
                .andExpect(jsonPath("$.data[0].exerciseName").value(EXERCISE_NAME));

        mvc.perform(delete(PATH + "/{id}", EXERCISE_ID).header(HttpHeaders.AUTHORIZATION, A_TOKEN))
                .andExpect(status().isOk());
        mvc.perform(delete(PATH + "/{id}", EXERCISE_ID).header(HttpHeaders.AUTHORIZATION, A_TOKEN))
                .andExpect(status().isOk());
        mvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, A_TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        assertEquals(0, preferenceCount());
    }

    @Test
    void readsAndDeletesOnlyForTheAuthenticatedMember() throws Exception {
        mvc.perform(put(PATH + "/{id}", EXERCISE_ID).header(HttpHeaders.AUTHORIZATION, A_TOKEN))
                .andExpect(status().isOk());
        mvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, B_TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(delete(PATH + "/{id}", EXERCISE_ID).header(HttpHeaders.AUTHORIZATION, B_TOKEN))
                .andExpect(status().isOk());
        mvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, A_TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].exerciseId").value(EXERCISE_ID));

        mvc.perform(put(PATH + "/{id}", EXERCISE_ID).header(HttpHeaders.AUTHORIZATION, B_TOKEN))
                .andExpect(status().isOk());
        assertEquals(2, preferenceCount());
        mvc.perform(delete(PATH + "/{id}", EXERCISE_ID).header(HttpHeaders.AUTHORIZATION, A_TOKEN))
                .andExpect(status().isOk());
        mvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, B_TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].exerciseId").value(EXERCISE_ID));
        assertEquals(1, preferenceCount());
    }

    @Test
    void rejectsInvalidOrMissingExerciseWithoutWriting() throws Exception {
        mvc.perform(put(PATH + "/{id}", 0).header(HttpHeaders.AUTHORIZATION, A_TOKEN))
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(delete(PATH + "/{id}", -1).header(HttpHeaders.AUTHORIZATION, A_TOKEN))
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(put(PATH + "/{id}", Long.MAX_VALUE).header(HttpHeaders.AUTHORIZATION, A_TOKEN))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("EXERCISE_NOT_FOUND"));
        assertEquals(0, preferenceCount());
    }

    @Test
    void requiresAnAuthenticatedMember() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mvc.perform(put(PATH + "/{id}", EXERCISE_ID)).andExpect(status().isUnauthorized());
        mvc.perform(delete(PATH + "/{id}", EXERCISE_ID)).andExpect(status().isUnauthorized());
        assertEquals(0, preferenceCount());
    }

    private int preferenceCount() {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM user_avoided_exercise WHERE user_id IN (?, ?)
                """, Integer.class, MEMBER_A, MEMBER_B);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableTransactionManagement
    @Import({AvoidedExerciseController.class, AvoidedExerciseService.class, GlobalExceptionHandler.class,
            SecurityConfig.class, AccountAccess.class, RestAuthenticationEntryPoint.class, RestAccessDeniedHandler.class})
    static class Config {
        @Bean
        DataSource dataSource() {
            return new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        }

        @Bean(initMethod = "migrate")
        Flyway flyway(DataSource dataSource) {
            return Flyway.configure().dataSource(dataSource).load();
        }

        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }

        @Bean
        DataSourceTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }

        @Bean
        JsonMapper jsonMapper() {
            return JsonMapper.builder().build();
        }

        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                long id = switch (token) {
                    case "preference-member-a" -> MEMBER_A;
                    case "preference-member-b" -> MEMBER_B;
                    default -> throw new BadJwtException("Unknown test token");
                };
                Instant now = Instant.now();
                return Jwt.withTokenValue(token).header("alg", "RS256").subject(Long.toString(id))
                        .issuedAt(now).expiresAt(now.plusSeconds(3600))
                        .claim("roles", List.of("MEMBER")).build();
            };
        }
    }
}
