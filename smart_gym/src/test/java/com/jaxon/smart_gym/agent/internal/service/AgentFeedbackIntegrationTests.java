package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;

import javax.sql.DataSource;

import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.jaxon.smart_gym.agent.internal.controller.AgentController;
import com.jaxon.smart_gym.agent.internal.controller.AgentFeedbackController;
import com.jaxon.smart_gym.agent.internal.dto.SubmitAgentFeedbackRequest;
import com.jaxon.smart_gym.agent.internal.mapper.AgentMessageMapper;
import com.jaxon.smart_gym.common.config.MybatisPlusConfig;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.exception.GlobalExceptionHandler;

import tools.jackson.databind.json.JsonMapper;

/** 隔离 MySQL，验证真实迁移、事务锁、消息查询和 HTTP 参数校验。 */
@Testcontainers(disabledWithoutDocker = true)
@SpringJUnitConfig(AgentFeedbackIntegrationTests.Configuration.class)
class AgentFeedbackIntegrationTests {
    private static final long USER = 96001L;
    private static final long OTHER = 96002L;
    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Autowired AgentFeedbackService feedbacks;
    @Autowired AgentMessageService messages;
    @Autowired AgentConversationService conversations;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    MockMvc mvc;
    String conversation;
    String assistant;
    String userMessage;

    @BeforeEach
    void setUp() {
        jdbc.update("INSERT IGNORE INTO sys_user (id,account,password_hash,display_name) VALUES (?,?,'unused','评价验收')", USER, "agent_feedback_owner");
        jdbc.update("INSERT IGNORE INTO sys_user (id,account,password_hash,display_name) VALUES (?,?,'unused','评价其他用户')", OTHER, "agent_feedback_other");
        conversation = newConversation(USER);
        userMessage = newMessage(conversation, 1, "USER");
        assistant = newMessage(conversation, 2, "ASSISTANT");
        mvc = MockMvcBuilders.standaloneSetup(new AgentFeedbackController(feedbacks),
                        new AgentController(conversations, messages, null, null))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        authenticate(USER);
    }

    @AfterEach
    void clearAuth() { SecurityContextHolder.clearContext(); }

    @Test
    void workoutRevisionExitHttpIsIdempotentAndChecksOwnership() throws Exception {
        String path = "/api/v1/agent/conversations/" + conversation + "/workout-revision";
        mvc.perform(get("/api/v1/agent/conversations/" + conversation))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.workoutRevision").isEmpty());
        mvc.perform(delete(path)).andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(delete(path)).andExpect(status().isOk());
        authenticate(OTHER);
        mvc.perform(delete(path)).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        assertEquals(0L, jdbc.queryForObject("SELECT workout_revision_dismissed_version FROM agent_conversation WHERE id=?", Long.class, conversation));
    }

    @Test
    void migrationCreatesUniqueFeedbackWithRatingConstraint() {
        assertEquals("31", jdbc.queryForObject("SELECT version FROM flyway_schema_history WHERE version='31' AND success=1", String.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(DISTINCT index_name) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='agent_feedback' AND index_name='uk_agent_feedback_user_message' AND non_unique=0", Integer.class));
        var failure = assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.update(
                "INSERT INTO agent_feedback (user_id,conversation_id,message_id,rating) VALUES (?,?,?,0)", USER, conversation, assistant));
        assertEquals(3819, ((java.sql.SQLException) failure.getMostSpecificCause()).getErrorCode());
        assertEquals(0, count());
    }

    @Test
    void postPersistsCanonicalFeedbackAndBothHistoryModesRestoreIt() throws Exception {
        var response = mvc.perform(post(url()).contentType("application/json")
                        .content(body(4, List.of("USEFUL", "ACCURATE", "USEFUL"), "  建议很实用  ")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.messageId").value(assistant))
                .andExpect(jsonPath("$.data.rating").value(4))
                .andExpect(jsonPath("$.data.tags[0]").value("ACCURATE"))
                .andExpect(jsonPath("$.data.tags[1]").value("USEFUL"))
                .andExpect(jsonPath("$.data.comment").value("建议很实用"))
                .andExpect(jsonPath("$.data.createdAt").isNotEmpty()).andReturn().getResponse();
        var saved = feedbacks.get(USER, conversation, assistant);
        assertEquals("建议很实用", saved.comment());
        assertEquals(1, count());
        var responseData = json.readTree(response.getContentAsByteArray()).path("data");
        assertEquals(java.time.OffsetDateTime.parse(responseData.path("createdAt").asText()).toInstant(),
                saved.createdAt().toInstant());
        assertEquals(USER, jdbc.queryForObject("SELECT user_id FROM agent_feedback WHERE message_id=?", Long.class, assistant));
        mvc.perform(get(messagesUrl())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].feedback").isEmpty())
                .andExpect(jsonPath("$.data.items[1].feedback.rating").value(4));
        mvc.perform(get(messagesUrl()).param("pagination", "cursor").param("beforeSequenceNo", "3").param("pageSize", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].feedback.comment").value("建议很实用"));
        mvc.perform(get(feedbackUrl())).andExpect(status().isOk()).andExpect(jsonPath("$.data.rating").value(4));
    }

    @Test
    void optionalTagsAndBlankCommentNormalizeForRetry() throws Exception {
        mvc.perform(post(url()).contentType("application/json")
                .content(json.writeValueAsString(Map.of("messageId", assistant, "rating", 5, "comment", "  "))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.tags").isEmpty())
                .andExpect(jsonPath("$.data.comment").isEmpty());
        mvc.perform(post(url()).contentType("application/json")
                .content(json.writeValueAsString(Map.of("messageId", assistant, "rating", 5))))
                .andExpect(status().isOk());
        assertEquals(1, count());
    }

    @Test
    void samePayloadReplaysEvenWithDifferentTransportKeysAndChangedPayloadConflicts() throws Exception {
        for (String key : List.of("first-attempt", "retry-after-lost-response")) {
            mvc.perform(post(url()).header("Idempotency-Key", key).contentType("application/json")
                            .content(body(4, List.of("USEFUL"), "很有帮助")))
                    .andExpect(status().isOk());
        }
        for (String changed : List.of(body(3, List.of("USEFUL"), "很有帮助"),
                body(4, List.of("ACCURATE"), "很有帮助"), body(4, List.of("USEFUL"), "新的说明"))) {
            mvc.perform(post(url()).contentType("application/json").content(changed))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("AGENT_FEEDBACK_ALREADY_SUBMITTED"));
        }
        assertEquals(1, count());
        assertEquals(4, feedbacks.get(USER, conversation, assistant).rating());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "6", "-1", "1.5", "null"})
    void invalidRatingIsRejectedWithoutWriting(String rating) throws Exception {
        mvc.perform(post(url()).contentType("application/json")
                        .content("{\"messageId\":\"" + assistant + "\",\"rating\":" + rating + "}"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        assertEquals(0, count());
    }

    @Test
    void invalidCommentTagsAndMessageIdAreRejected() throws Exception {
        for (String invalid : List.of(body(5, List.of(), "字".repeat(201)),
                body(5, List.of(" "), ""), body(5, List.of("字".repeat(33)), ""),
                body(5, java.util.Collections.nCopies(11, "USEFUL"), ""),
                "{\"rating\":5}", "{\"messageId\":\"\",\"rating\":5}")) {
            mvc.perform(post(url()).contentType("application/json").content(invalid))
                    .andExpect(status().isUnprocessableContent());
        }
        assertEquals(0, count());
    }

    @Test
    void cannotRateUserMessageAndCannotUseMessageFromAnotherConversation() throws Exception {
        mvc.perform(post(url()).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("messageId", userMessage, "rating", 5))))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("AGENT_FEEDBACK_MESSAGE_INVALID"));
        String otherConversation = newConversation(USER);
        String otherMessage = newMessage(otherConversation, 1, "ASSISTANT");
        mvc.perform(post(url()).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("messageId", otherMessage, "rating", 5))))
                .andExpect(status().isNotFound());
        mvc.perform(get(messagesUrl() + "/" + otherMessage + "/feedback")).andExpect(status().isNotFound());
        assertEquals(0, count());
    }

    @Test
    void anotherUserCannotSubmitReadOrLoadFeedback() throws Exception {
        feedbacks.submit(USER, conversation, request(5));
        authenticate(OTHER);
        mvc.perform(post(url()).contentType("application/json").content(body(4, List.of(), "")))
                .andExpect(status().isNotFound());
        mvc.perform(get(feedbackUrl())).andExpect(status().isNotFound());
        mvc.perform(get(messagesUrl())).andExpect(status().isNotFound());
        mvc.perform(get(messagesUrl()).param("pagination", "cursor")).andExpect(status().isNotFound());
        assertEquals(1, count());
    }

    @Test
    void missingLoginDoesNotWrite() throws Exception {
        SecurityContextHolder.clearContext();
        mvc.perform(post(url()).contentType("application/json").content(body(4, List.of(), "")))
                .andExpect(status().isUnauthorized());
        assertEquals(0, count());
    }

    @Test
    void archivedConversationAllowsReadAndReplayButNoNewFeedback() throws Exception {
        var saved = feedbacks.submit(USER, conversation, request(5));
        String anotherAssistant = newMessage(conversation, 3, "ASSISTANT");
        jdbc.update("UPDATE agent_conversation SET status='ARCHIVED' WHERE id=?", conversation);
        assertEquals(saved, feedbacks.submit(USER, conversation, request(5)));
        mvc.perform(get(feedbackUrl())).andExpect(status().isOk()).andExpect(jsonPath("$.data.rating").value(5));
        mvc.perform(get(messagesUrl())).andExpect(status().isOk()).andExpect(jsonPath("$.data.items[1].feedback.rating").value(5));
        mvc.perform(post(url()).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("messageId", anotherAssistant, "rating", 5))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("AGENT_CONVERSATION_ARCHIVED"));
        assertEquals(1, count());
    }

    @Test
    void deletedConversationHidesExistingFeedbackAndRejectsSubmission() throws Exception {
        feedbacks.submit(USER, conversation, request(5));
        jdbc.update("UPDATE agent_conversation SET status='DELETED' WHERE id=?", conversation);
        mvc.perform(get(feedbackUrl())).andExpect(status().isNotFound());
        mvc.perform(post(url()).contentType("application/json").content(body(5, List.of(), "")))
                .andExpect(status().isNotFound());
    }

    @Test
    void unratedMessageReturnsNullAndEmptyHistoryReturnsNoItems() throws Exception {
        mvc.perform(get(feedbackUrl())).andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        String empty = newConversation(USER);
        assertTrue(messages.listMessages(USER, empty, 1, 50).items().isEmpty());
        assertTrue(messages.listMessagesByCursor(USER, empty, null, 50).items().isEmpty());
    }

    @Test
    void parallelIdenticalSubmissionsSaveOneRecord() throws Exception {
        var results = parallel(6, index -> feedbacks.submit(USER, conversation, request(4)));
        assertEquals(1, count());
        assertTrue(results.stream().allMatch(results.getFirst()::equals));
    }

    @Test
    void parallelDifferentRatingsDoNotOverwriteWinner() throws Exception {
        var results = parallel(2, index -> {
            try {
                return feedbacks.submit(USER, conversation, request(index + 3)).rating().toString();
            } catch (BusinessException error) {
                assertEquals(HttpStatus.CONFLICT, error.getStatus());
                return error.getCode();
            }
        });
        assertEquals(1, count());
        assertEquals(1, results.stream().filter("AGENT_FEEDBACK_ALREADY_SUBMITTED"::equals).count());
        assertTrue(results.contains(feedbacks.get(USER, conversation, assistant).rating().toString()));
    }

    private SubmitAgentFeedbackRequest request(int rating) {
        return new SubmitAgentFeedbackRequest(assistant, BigDecimal.valueOf(rating), List.of(), null);
    }
    private String body(int rating, List<String> tags, String comment) {
        return json.writeValueAsString(Map.of("messageId", assistant, "rating", rating, "tags", tags, "comment", comment));
    }
    private String url() { return "/api/v1/agent/conversations/" + conversation + "/feedback"; }
    private String messagesUrl() { return "/api/v1/agent/conversations/" + conversation + "/messages"; }
    private String feedbackUrl() { return messagesUrl() + "/" + assistant + "/feedback"; }
    private int count() { return jdbc.queryForObject("SELECT COUNT(*) FROM agent_feedback WHERE conversation_id=?", Integer.class, conversation); }
    private String newConversation(long userId) {
        String id = "conv_fb_" + UUID.randomUUID();
        jdbc.update("INSERT INTO agent_conversation (id,user_id,title) VALUES (?,?,'评价验收')", id, userId);
        return id;
    }
    private String newMessage(String conversationId, int sequence, String role) {
        String id = "msg_fb_" + UUID.randomUUID();
        jdbc.update("INSERT INTO agent_message (id,conversation_id,sequence_no,role,content) VALUES (?,?,?,?,?)", id, conversationId, sequence, role, "测试消息");
        jdbc.update("UPDATE agent_conversation SET last_message_sequence=? WHERE id=?", sequence, conversationId);
        return id;
    }
    private void authenticate(long userId) {
        var jwt = Jwt.withTokenValue("feedback-fixture").header("alg", "none").subject(Long.toString(userId)).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }
    private <T> List<T> parallel(int concurrency, IntFunction<T> action) throws Exception {
        var ready = new CountDownLatch(concurrency);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(concurrency)) {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < concurrency; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("并发启动超时");
                    return action.apply(index);
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            List<T> results = new ArrayList<>();
            for (var future : futures) results.add(future.get(20, TimeUnit.SECONDS));
            return results;
        }
    }

    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = AgentMessageMapper.class)
    @Import({MybatisPlusConfig.class, AgentFeedbackService.class, AgentMessageService.class, AgentConversationService.class})
    static class Configuration {
        @Bean DataSource dataSource() { return new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()); }
        @Bean(initMethod = "migrate") Flyway flyway(DataSource source) { return Flyway.configure().dataSource(source).load(); }
        @Bean SqlSessionFactory sqlSessionFactory(DataSource source, Flyway flyway, MybatisPlusInterceptor interceptor) throws Exception {
            var configuration = new MybatisConfiguration();
            configuration.setMapUnderscoreToCamelCase(true);
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(source);
            factory.setConfiguration(configuration);
            factory.setPlugins(interceptor);
            return factory.getObject();
        }
        @Bean PlatformTransactionManager transactionManager(DataSource source) { return new DataSourceTransactionManager(source); }
        @Bean JdbcTemplate jdbcTemplate(DataSource source) { return new JdbcTemplate(source); }
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
    }
}
