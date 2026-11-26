package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.ArrayList;
import java.util.List;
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
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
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
import com.jaxon.smart_gym.agent.internal.domain.AgentConversationStatus;
import com.jaxon.smart_gym.agent.internal.dto.SendMessageRequest;
import com.jaxon.smart_gym.agent.internal.mapper.AgentMessageMapper;
import com.jaxon.smart_gym.common.config.MybatisPlusConfig;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.exception.GlobalExceptionHandler;
import tools.jackson.databind.json.JsonMapper;

/** 真实事务/MyBatis/隔离 MySQL。使用生产依赖注入，不补字段或绕过后端问题。 */
@Testcontainers(disabledWithoutDocker = true)
@SpringJUnitConfig(AgentMessageIdempotencyIntegrationTests.TestConfiguration.class)
class AgentMessageIdempotencyIntegrationTests {
    private static final long USER = 95001L;
    private static final long OTHER_USER = 95002L;
    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName("agent_message_idempotency_test").withCommand("--skip-log-bin");
    @Autowired AgentRunTransactionService transactions;
    @Autowired AgentMessageService messages;
    @Autowired AgentConversationService conversations;
    @Autowired AgentRunService runs;
    @Autowired AgentTaskService tasks;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    String conversation;
    ThreadPoolTaskExecutor executor;
    AgentRunOrchestrator orchestrator;
    AgentStreamService streams;
    MockMvc mvc;

    @BeforeEach
    void setUp() {
        jdbc.execute("DROP TRIGGER IF EXISTS fail_agent_run_insert");
        jdbc.update("INSERT IGNORE INTO sys_user (id,account,password_hash,display_name) VALUES (?,?,'unused','幂等验收用户')", USER, "message_idempotency_user");
        jdbc.update("INSERT IGNORE INTO sys_user (id,account,password_hash,display_name) VALUES (?,?,'unused','其他验收用户')", OTHER_USER, "message_idempotency_other");
        conversation = newConversation(USER);
        executor = mock(ThreadPoolTaskExecutor.class);
        orchestrator = mock(AgentRunOrchestrator.class);
        streams = new AgentStreamService(transactions,
                new AgentTaskDispatcher(tasks, mock(AgentTaskWorker.class), executor));
        mvc = MockMvcBuilders.standaloneSetup(new AgentController(
                        conversations, messages, runs, streams))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        authenticate(USER);
    }

    @AfterEach
    void clearSecurity() { SecurityContextHolder.clearContext(); }

    @Test
    void messageMigrationRetainsCounterHashAndUniqueRequestRun() {
        assertEquals("22", jdbc.queryForObject(
                "SELECT version FROM flyway_schema_history WHERE success=1 AND version='22'", String.class));
        assertEquals(1, count("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='agent_message' AND column_name='request_hash'"));
        assertEquals("utf8mb4_0900_bin", jdbc.queryForObject("SELECT collation_name FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='agent_message' AND column_name='client_message_id'", String.class));
        assertEquals(1, count("SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='agent_run' AND index_name='uk_agent_run_request_message' AND non_unique=0"));
        assertCounts(0, 0, 0);
    }

    @Test
    void sameRequestReusesMessageRunAndStep() {
        var first = start("same-id");
        var second = start("same-id");
        assertTrue(first.created());
        assertFalse(second.created());
        assertEquals(first.run().getId(), second.run().getId());
        assertCounts(1, 1, 1);
        assertEquals(1, count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node='SAVE_USER_MESSAGE'", first.run().getId()));
        assertEquals(first.run().getId(), jdbc.queryForObject(
                "SELECT run_id FROM agent_message WHERE id=?", String.class, first.run().getRequestMessageId()));
    }

    @Test
    void sameIdWithDifferentContentConflicts() {
        start("same-id");
        var changed = new SendMessageRequest("另一条请求", "same-id", context());
        assertConflict(changed, "AGENT_MESSAGE_ID_REUSED");
        assertCounts(1, 1, 1);
    }

    @Test
    void sameIdWithDifferentDateConflicts() {
        start("same-id");
        assertConflict(new SendMessageRequest("请帮我制定训练计划", "same-id",
                new SendMessageRequest.MessageContext("2026-11-19", "Asia/Shanghai")), "AGENT_MESSAGE_ID_REUSED");
        assertCounts(1, 1, 1);
    }

    @Test
    void sameIdWithDifferentTimezoneConflicts() {
        start("same-id");
        assertConflict(new SendMessageRequest("请帮我制定训练计划", "same-id",
                new SendMessageRequest.MessageContext("2026-11-18", "UTC")), "AGENT_MESSAGE_ID_REUSED");
        assertCounts(1, 1, 1);
    }

    @Test
    void missingContextReplaysButDiffersFromExplicitContext() {
        var request = new SendMessageRequest("请帮我制定训练计划", "same-id", null);
        var first = transactions.start(USER, conversation, request);
        var second = transactions.start(USER, conversation, request);
        assertFalse(second.created());
        assertEquals(first.run().getId(), second.run().getId());
        assertConflict(request("same-id"), "AGENT_MESSAGE_ID_REUSED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"RUNNING", "COMPLETED", "WAITING_CONFIRMATION", "CONFIRMED", "REJECTED", "FAILED"})
    void replayDoesNotResetRunStatus(String status) {
        var first = start("status-id");
        jdbc.update("UPDATE agent_run SET status=?,error_code='MODEL_UNAVAILABLE' WHERE id=?", status, first.run().getId());
        var replay = start("status-id");
        assertFalse(replay.created());
        assertEquals(status, replay.run().getStatus());
        assertEquals(first.run().getId(), replay.run().getId());
        assertCounts(1, 1, 1);
    }

    @Test
    void explicitNewAttemptAfterFailureCreatesNewRun() {
        var first = start("first");
        jdbc.update("UPDATE agent_run SET status='FAILED',error_code='MODEL_UNAVAILABLE' WHERE id=?", first.run().getId());
        assertFalse(start("first").created());
        assertTrue(start("new-attempt").created());
        assertCounts(2, 2, 2);
    }

    @Test
    void anotherUserCannotReplayConversation() {
        start("owned");
        var error = assertThrows(BusinessException.class,
                () -> transactions.start(OTHER_USER, conversation, request("owned")));
        assertEquals(HttpStatus.NOT_FOUND, error.getStatus());
        assertCounts(1, 1, 1);
    }

    @Test
    void sameClientIdInDifferentConversationsIsIndependent() {
        var first = start("shared");
        var second = transactions.start(USER, newConversation(USER), request("shared"));
        assertTrue(first.created());
        assertTrue(second.created());
        assertNotEquals(first.run().getId(), second.run().getId());
    }

    @Test
    void clientIdIsCaseSensitive() {
        start("client-ABC");
        start("client-abc");
        assertCounts(2, 2, 2);
    }

    @Test
    void legacyMessageWithoutHashIsNotReexecuted() {
        start("legacy");
        jdbc.update("UPDATE agent_message SET request_hash=NULL WHERE conversation_id=?", conversation);
        assertConflict(request("legacy"), "AGENT_MESSAGE_LEGACY_REPLAY_UNSUPPORTED");
        assertCounts(1, 1, 1);
    }

    @Test
    void concurrentSameRequestCreatesOnlyOneRun() throws Exception {
        var results = parallel(8, index -> start("concurrent"));
        assertEquals(1, results.stream().filter(AgentRunStartResult::created).count());
        assertEquals(1, results.stream().map(result -> result.run().getId()).distinct().count());
        assertCounts(1, 1, 1);
    }

    @Test
    void concurrentDifferentRequestsAllocateUniqueSequences() throws Exception {
        parallel(8, index -> start("different-" + index));
        assertCounts(8, 8, 8);
        assertSequences(8);
    }

    @Test
    void concurrentConflictingRequestsHaveOneWinner() throws Exception {
        var results = parallel(2, index -> {
            try {
                return transactions.start(USER, conversation, new SendMessageRequest("请求-" + index, "conflict", context())).created() ? "CREATED" : "REUSED";
            } catch (BusinessException error) { return error.getCode(); }
        });
        assertEquals(1, results.stream().filter("CREATED"::equals).count());
        assertEquals(1, results.stream().filter("AGENT_MESSAGE_ID_REUSED"::equals).count());
        assertCounts(1, 1, 1);
    }

    @Test
    void assistantWriterSharesSequenceAllocation() throws Exception {
        var first = start("first");
        parallel(8, index -> index == 0
                ? messages.saveAssistantMessage(USER, conversation, first.run().getId(), "助手回复")
                : start("next-" + index));
        assertCounts(9, 8, 9);
        assertSequences(9);
    }

    @Test
    void assistantAppendAdvancesConversationSequenceWithoutSubmissionPath() {
        // 直接验证助手路径，不经过请求指纹，独立发现 Mapper 参数绑定错误。
        var saved = messages.saveAssistantMessage(USER, conversation, "run-logical-link", "助手回复");
        assertEquals(1, saved.getSequenceNo());
        assertCounts(1, 0, 1);
    }

    @Test
    void runInsertFailureRollsBackMessageAndSequence() {
        jdbc.execute("CREATE TRIGGER fail_agent_run_insert BEFORE INSERT ON agent_run FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='injected run insert failure'");
        try {
            var error = assertThrows(DataAccessException.class, () -> start("rollback"));
            assertTrue(rootMessage(error).contains("injected run insert failure"), "必须实际到达 Run 插入故障点");
            assertCounts(0, 0, 0);
        } finally { jdbc.execute("DROP TRIGGER IF EXISTS fail_agent_run_insert"); }
    }

    @Test
    void uniqueConstraintRejectsTwoRunsForOneRequestMessage() {
        var first = start("unique");
        assertThrows(DuplicateKeyException.class, () -> jdbc.update(
                "INSERT INTO agent_run (id,conversation_id,user_id,request_message_id) VALUES (?,?,?,?)",
                "run_duplicate_" + UUID.randomUUID(), conversation, USER, first.run().getRequestMessageId()));
        assertCounts(1, 1, 1);
    }

    @Test
    void duplicateSseRequestDispatchesOnlyOnce() {
        streams.open(USER, conversation, request("sse"), "first");
        streams.open(USER, conversation, request("sse"), "retry");
        verify(executor, times(1)).execute(any(Runnable.class));
        verifyNoInteractions(orchestrator);
        assertCounts(1, 1, 1);
    }

    @Test
    void httpRetryReturnsOriginalRunAndSupportsGetRecovery() throws Exception {
        var first = mvc.perform(post(url()).contentType("application/json").accept("text/event-stream", "application/json")
                        .content(json.writeValueAsString(request("http"))))
                .andExpect(status().isOk()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.request().asyncStarted()).andReturn();
        var savedRun = jdbc.queryForObject("SELECT id FROM agent_run WHERE conversation_id=?", String.class, conversation);
        var retry = mvc.perform(post(url()).contentType("application/json").accept("text/event-stream", "application/json")
                        .content(json.writeValueAsString(request("http"))))
                .andExpect(status().isOk()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.request().asyncStarted()).andReturn();
        mvc.perform(asyncDispatch(retry)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("event:run_reused")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(savedRun)));
        mvc.perform(get("/api/v1/agent/runs/" + savedRun))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.runId").value(savedRun))
                .andExpect(jsonPath("$.data.status").value("RUNNING"));
        assertTrue(first.getResponse().getContentAsString().contains("accepted"));
        verify(executor, times(1)).execute(any(Runnable.class));
        assertCounts(1, 1, 1);
    }

    @Test
    void httpDifferentBodyReturns409AndAnotherUserGets404() throws Exception {
        start("http-conflict");
        mvc.perform(post(url()).contentType("application/json").accept("text/event-stream", "application/json")
                        .content(json.writeValueAsString(new SendMessageRequest("不同正文", "http-conflict", context()))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("AGENT_MESSAGE_ID_REUSED"));
        authenticate(OTHER_USER);
        mvc.perform(post(url()).contentType("application/json").accept("text/event-stream", "application/json")
                        .content(json.writeValueAsString(request("http-conflict"))))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        verifyNoInteractions(executor);
        assertCounts(1, 1, 1);
    }

    @Test
    void conversationCanBeArchivedReadRestoredAndDeletedThroughHttp() throws Exception {
        String runId = start("archive-history").run().getId();
        jdbc.update("UPDATE agent_run SET status='COMPLETED' WHERE id=?", runId);
        String base = "/api/v1/agent/conversations";
        String detail = base + "/" + conversation;
        String runUrl = "/api/v1/agent/runs/" + runId;

        mvc.perform(patch(detail + "/status").contentType("application/json").content("{\"status\":\"ARCHIVED\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ARCHIVED"));
        mvc.perform(get(base).param("pageSize", "100"))
                .andExpect(jsonPath("$.data.items[?(@.id == '%s')]".formatted(conversation)).isEmpty());
        mvc.perform(get(base).param("status", "ARCHIVED"))
                .andExpect(jsonPath("$.data.items[?(@.id == '%s')]".formatted(conversation)).isNotEmpty());
        mvc.perform(get(detail)).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ARCHIVED"));
        mvc.perform(get(url())).andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].runId").value(runId));
        mvc.perform(get(runUrl)).andExpect(status().isOk());
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(BusinessException.class, () -> start("archived")).getStatus());

        authenticate(OTHER_USER);
        mvc.perform(patch(detail + "/status").contentType("application/json").content("{\"status\":\"ACTIVE\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(delete(detail)).andExpect(status().isNotFound());
        mvc.perform(get(base).param("status", "ARCHIVED"))
                .andExpect(jsonPath("$.data.items[?(@.id == '%s')]".formatted(conversation)).isEmpty());

        authenticate(USER);
        mvc.perform(patch(detail + "/status").contentType("application/json").content("{\"status\":\"ACTIVE\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ACTIVE"));
        var resumedRun = start("after-restore").run();
        jdbc.update("UPDATE agent_run SET status='COMPLETED' WHERE id=?", resumedRun.getId());
        mvc.perform(delete(detail)).andExpect(status().isNoContent());
        mvc.perform(delete(detail)).andExpect(status().isNoContent());
        mvc.perform(get(detail)).andExpect(status().isNotFound());
        mvc.perform(get(url())).andExpect(status().isNotFound());
        mvc.perform(get(runUrl)).andExpect(status().isNotFound());
        mvc.perform(get(base).param("pageSize", "100"))
                .andExpect(jsonPath("$.data.items[?(@.id == '%s')]".formatted(conversation)).isEmpty());
        assertCounts(2, 2, 2);
    }

    @Test
    void onlyOwnerCanRenameVisibleConversationAndNewTitlePersists() throws Exception {
        start("rename-history");
        String base = "/api/v1/agent/conversations";
        String detail = base + "/" + conversation;
        String titlePath = detail + "/title";
        mvc.perform(patch(titlePath).contentType("application/json").content("{\"title\":\"  下肢训练讨论  \"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.title").value("下肢训练讨论"));
        mvc.perform(get(detail)).andExpect(jsonPath("$.data.title").value("下肢训练讨论"));
        var listResponse = mvc.perform(get(base).param("pageSize", "100"))
                .andExpect(status().isOk()).andReturn().getResponse();
        var items = json.readTree(listResponse.getContentAsByteArray()).path("data").path("items");
        boolean renamedItemFound = false;
        for (var item : items) {
            if (conversation.equals(item.path("id").asText())) {
                assertEquals("下肢训练讨论", item.path("title").asText());
                renamedItemFound = true;
                break;
            }
        }
        assertTrue(renamedItemFound, "会话列表应包含重命名后的会话");
        assertCounts(1, 1, 1);

        for (String invalidJson : List.of("{}", "{\"title\":\"   \"}",
                json.writeValueAsString(java.util.Map.of("title", "字".repeat(256))))) {
            mvc.perform(patch(titlePath).contentType("application/json").content(invalidJson))
                    .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
        authenticate(OTHER_USER);
        mvc.perform(patch(titlePath).contentType("application/json").content("{\"title\":\"其他会员\"}"))
                .andExpect(status().isNotFound());
        authenticate(USER);
        mvc.perform(get(detail)).andExpect(jsonPath("$.data.title").value("下肢训练讨论"));

        jdbc.update("UPDATE agent_run SET status='COMPLETED' WHERE conversation_id=?", conversation);
        conversations.updateStatus(USER, conversation, AgentConversationStatus.ARCHIVED);
        mvc.perform(patch(titlePath).contentType("application/json").content("{\"title\":\"训练历史\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ARCHIVED"))
                .andExpect(jsonPath("$.data.title").value("训练历史"));
        conversations.delete(USER, conversation);
        mvc.perform(patch(titlePath).contentType("application/json").content("{\"title\":\"已删除对话\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void simultaneousSubmissionAndArchiveEitherStartsRunOrArchivesConversation() throws Exception {
        var results = parallel(2, index -> {
            try {
                if (index == 0) {
                    start("race-archive");
                    return "STARTED";
                }
                return conversations.updateStatus(USER, conversation,
                        AgentConversationStatus.ARCHIVED).status();
            } catch (BusinessException error) {
                return error.getCode();
            }
        });
        if (results.getFirst().equals("STARTED")) {
            assertEquals(List.of("STARTED", "AGENT_CONVERSATION_BUSY"), results);
            assertCounts(1, 1, 1);
            assertEquals("AGENT_CONVERSATION_BUSY", assertThrows(BusinessException.class,
                    () -> conversations.delete(USER, conversation)).getCode());
        } else {
            assertEquals(List.of("RESOURCE_NOT_FOUND", "ARCHIVED"), results);
            assertCounts(0, 0, 0);
        }
    }

    @Test
    void invalidHttpRequestIsRejectedBeforeCreatingRows() throws Exception {
        mvc.perform(post(url()).contentType("application/json").accept("text/event-stream", "application/json")
                        .content("{\"content\":\" \",\"clientMessageId\":\"invalid\"}"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        assertCounts(0, 0, 0);
        verifyNoInteractions(executor);
    }

    private AgentRunStartResult start(String key) { return transactions.start(USER, conversation, request(key)); }
    private SendMessageRequest request(String key) { return new SendMessageRequest("请帮我制定训练计划", key, context()); }
    private SendMessageRequest.MessageContext context() { return new SendMessageRequest.MessageContext("2026-11-18", "Asia/Shanghai"); }
    private String url() { return "/api/v1/agent/conversations/" + conversation + "/messages"; }
    private void authenticate(long userId) {
        var jwt = Jwt.withTokenValue("local-fixture").header("alg", "none").subject(Long.toString(userId)).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }
    private String newConversation(long userId) {
        String id = "conv_idempotency_" + UUID.randomUUID();
        jdbc.update("INSERT INTO agent_conversation (id,user_id,title) VALUES (?,?,'消息幂等验收')", id, userId);
        return id;
    }
    private void assertConflict(SendMessageRequest request, String code) {
        var error = assertThrows(BusinessException.class, () -> transactions.start(USER, conversation, request));
        assertEquals(HttpStatus.CONFLICT, error.getStatus());
        assertEquals(code, error.getCode());
    }
    private int count(String sql, Object... args) { return jdbc.queryForObject(sql, Integer.class, args); }
    private void assertCounts(int messageCount, int runCount, int sequence) {
        assertEquals(messageCount, count("SELECT COUNT(*) FROM agent_message WHERE conversation_id=?", conversation));
        assertEquals(runCount, count("SELECT COUNT(*) FROM agent_run WHERE conversation_id=?", conversation));
        assertEquals(sequence, count("SELECT last_message_sequence FROM agent_conversation WHERE id=?", conversation));
    }
    private void assertSequences(int size) {
        assertEquals(java.util.stream.IntStream.rangeClosed(1, size).boxed().toList(), jdbc.queryForList(
                "SELECT sequence_no FROM agent_message WHERE conversation_id=? ORDER BY sequence_no", Integer.class, conversation));
    }
    private String rootMessage(Throwable error) {
        while (error.getCause() != null) error = error.getCause();
        return error.getMessage();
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

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = AgentMessageMapper.class)
    @Import({MybatisPlusConfig.class, AgentConversationService.class, AgentMessageService.class, AgentRunService.class, AgentRunTransactionService.class, AgentMessageRequestFingerprint.class, AgentTaskTestConfiguration.class})
    static class TestConfiguration {
        @Bean DataSource dataSource() { return new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()); }
        @Bean(initMethod = "migrate") Flyway flyway(DataSource source) { return Flyway.configure().dataSource(source).load(); }
        @Bean SqlSessionFactory sqlSessionFactory(DataSource source, Flyway flyway,
                MybatisPlusInterceptor interceptor) throws Exception {
            var config = new MybatisConfiguration();
            config.setMapUnderscoreToCamelCase(true);
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(source);
            factory.setConfiguration(config);
            factory.setPlugins(interceptor);
            return factory.getObject();
        }
        @Bean PlatformTransactionManager transactionManager(DataSource source) { return new DataSourceTransactionManager(source); }
        @Bean JdbcTemplate jdbcTemplate(DataSource source) { return new JdbcTemplate(source); }
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
    }
}
