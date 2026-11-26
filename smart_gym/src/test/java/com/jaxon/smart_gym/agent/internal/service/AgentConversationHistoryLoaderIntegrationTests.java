package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Stream;
import javax.sql.DataSource;

import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.jaxon.smart_gym.agent.internal.mapper.AgentMessageMapper;
import com.jaxon.smart_gym.agent.internal.model.AgentChatMessage;
import com.jaxon.smart_gym.agent.internal.model.AgentHistoryWindow;
import com.jaxon.smart_gym.common.exception.BusinessException;

/** 真实MySQL/MyBatis/Flyway/事务；小预算验证SQL边界及有限扫描，无外部模型和开发库。 */
@Testcontainers
@SpringJUnitConfig(AgentConversationHistoryLoaderIntegrationTests.TestConfiguration.class)
@TestPropertySource(properties = {"smartgym.agent.history.max-messages=4",
        "smartgym.agent.history.max-characters=40", "smartgym.agent.history.candidate-limit=8"})
class AgentConversationHistoryLoaderIntegrationTests {
    private static final long USER = 97801L, OTHER_USER = 97802L;
    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4").withDatabaseName("agent_history_test");
    @Autowired AgentConversationHistoryLoader history;
    @Autowired JdbcTemplate jdbc;
    @Autowired HistorySqlProbe probe;
    private String conversation;

    @BeforeEach
    void setUp() {
        conversation = newConversation(USER);
        probe.reads.clear();
    }

    @Test
    void usesRequestSequenceBoundaryEvenWhenLaterRunHasAlreadyCompleted() {
        message(conversation, "old", 1, "USER", "历史问题");
        message(conversation, "old", 2, "ASSISTANT", "历史回答");
        String anchor = message(conversation, "current", 3, "USER", "当前问题");
        message(conversation, "future", 4, "USER", "后发问题");
        message(conversation, "future", 5, "ASSISTANT", "后发回答");
        // 时间戳故意反转，历史边界仍须只由sequence_no决定。
        jdbc.update("UPDATE agent_message SET created_at='2000-01-01 00:00:00' WHERE conversation_id=? AND sequence_no>=3", conversation);
        var window = load("current", anchor);
        assertContents(window, "历史问题", "历史回答");
        assertEquals(2, window.candidateMessageCount());
        assertEquals(0, window.discardedMessageCount());
    }

    @Test
    void userBeforeAnchorWithAnswerAfterAnchorCannotFormAHistoryTurn() {
        message(conversation, "complete", 1, "USER", "完整问");
        message(conversation, "complete", 2, "ASSISTANT", "完整答");
        message(conversation, "slow", 3, "USER", "还未完成");
        String anchor = message(conversation, "current", 4, "USER", "当前");
        message(conversation, "slow", 5, "ASSISTANT", "后来回答");
        var window = load("current", anchor);
        assertContents(window, "完整问", "完整答");
        assertEquals(3, window.candidateMessageCount());
        assertEquals(1, window.discardedMessageCount());
    }

    @Test
    void filtersInternalRolesAndOtherConversationsBeforeApplyingTheCandidateBudget() {
        message(conversation, "old", 1, "USER", "业务问题");
        String answer = message(conversation, "old", 2, "ASSISTANT", "业务回答");
        jdbc.update("UPDATE agent_message SET content_json=JSON_OBJECT('internal','绝不能进入历史的结构化草稿') WHERE id=?", answer);
        for (int seq = 3; seq <= 14; seq++) {
            message(conversation, "internal" + seq, seq, seq % 2 == 0 ? "SYSTEM" : "TOOL", "内部数据");
        }
        String other = newConversation(USER);
        message(other, "other", 1, "USER", "同用户另一会话");
        message(other, "other", 2, "ASSISTANT", "另一会话回答");
        String foreign = newConversation(OTHER_USER);
        message(foreign, "foreign", 1, "USER", "其他用户隐私");
        message(foreign, "foreign", 2, "ASSISTANT", "其他用户回答");
        String anchor = message(conversation, "current", 15, "USER", "当前");
        var window = load("current", anchor);
        assertContents(window, "业务问题", "业务回答");
        assertEquals(2, window.candidateMessageCount());
        assertFalse(window.candidateLimitReached());
    }

    @Test
    void appliesConfiguredMessageBudgetAndDetectsOneExtraCandidate() {
        for (int turn = 1; turn <= 5; turn++) {
            message(conversation, "turn" + turn, turn * 2 - 1, "USER", "问" + turn);
            message(conversation, "turn" + turn, turn * 2, "ASSISTANT", "答" + turn);
        }
        String anchor = message(conversation, "current", 11, "USER", "当前");
        var window = load("current", anchor);
        assertContents(window, "问4", "答4", "问5", "答5");
        assertEquals(8, window.candidateMessageCount());
        assertEquals(8L, window.characterCount());
        assertEquals(4, window.discardedMessageCount());
        assertTrue(window.candidateLimitReached());
        assertTrue(window.messageLimitReached());
        assertFalse(window.characterLimitReached());
    }

    @Test
    void doesNotScanPastCandidateLimitToFindOlderCompleteTurns() {
        message(conversation, "old", 1, "USER", "旧问题");
        message(conversation, "old", 2, "ASSISTANT", "旧回答");
        for (int seq = 3; seq <= 20; seq++) message(conversation, "incomplete" + seq, seq, "USER", "孤立提问");
        String anchor = message(conversation, "current", 21, "USER", "当前");
        var window = load("current", anchor);
        assertContents(window);
        assertEquals(8, window.candidateMessageCount());
        assertEquals(8, window.discardedMessageCount());
        assertTrue(window.candidateLimitReached());
        assertFalse(window.messageLimitReached());
        assertFalse(window.characterLimitReached());
    }

    @Test
    void characterBudgetCanReturnEmptyWithoutReusingAnOlderShortTurn() {
        message(conversation, "old", 1, "USER", "旧问");
        message(conversation, "old", 2, "ASSISTANT", "旧答");
        message(conversation, "long", 3, "USER", "长".repeat(40));
        message(conversation, "long", 4, "ASSISTANT", "答");
        String anchor = message(conversation, "current", 5, "USER", "当前");
        var window = load("current", anchor);
        assertContents(window);
        assertEquals(4, window.candidateMessageCount());
        assertEquals(4, window.discardedMessageCount());
        assertTrue(window.characterLimitReached());
        assertFalse(window.messageLimitReached());
    }

    @Test
    void exactlyEightCandidatesDoNotSetTheLookaheadFlag() {
        for (int seq = 1; seq <= 8; seq++) message(conversation, "pending" + seq, seq, "USER", "待回答");
        String anchor = message(conversation, "current", 9, "USER", "当前");
        var window = load("current", anchor);
        assertEquals(8, window.candidateMessageCount());
        assertFalse(window.candidateLimitReached());
    }

    @ParameterizedTest
    @ValueSource(strings = {"user", "conversation", "run", "message", "assistant", "zero", "archived"})
    void rejectsUntrustedAnchorOrInactiveConversation(String mismatch) {
        String anchor = message(conversation, "current", 1, "USER", "当前");
        String answer = message(conversation, "current", 2, "ASSISTANT", "回答");
        Long user = USER;
        String target = conversation, run = "current", requestId = anchor;
        switch (mismatch) {
            case "user" -> user = OTHER_USER;
            case "conversation" -> target = newConversation(USER);
            case "run" -> run = "wrong_run";
            case "message" -> requestId = "missing_message";
            case "assistant" -> requestId = answer;
            case "zero" -> jdbc.update("UPDATE agent_message SET sequence_no=0 WHERE id=?", anchor);
            case "archived" -> jdbc.update("UPDATE agent_conversation SET status='ARCHIVED' WHERE id=?", conversation);
            default -> fail("未知测试场景");
        }
        assertNotFound(user, target, run, requestId);
    }

    @ParameterizedTest
    @MethodSource("invalidArguments")
    void rejectsMissingTrustedIdentifiers(Long user, String target, String run, String requestId) {
        assertNotFound(user, target, run, requestId);
    }

    static Stream<Arguments> invalidArguments() {
        return Stream.of(Arguments.of(null, "conv", "run", "msg"),
                Arguments.of(USER, null, "run", "msg"), Arguments.of(USER, " \n", "run", "msg"),
                Arguments.of(USER, "conv", null, "msg"), Arguments.of(USER, "conv", "", "msg"),
                Arguments.of(USER, "conv", "run", null), Arguments.of(USER, "conv", "run", " "));
    }

    @Test
    void repeatedLoadsDoNotWriteMessagesOrConversationState() {
        message(conversation, "old", 1, "USER", "原文");
        message(conversation, "old", 2, "ASSISTANT", "回答");
        String anchor = message(conversation, "current", 3, "USER", "当前");
        var beforeMessages = jdbc.queryForList("SELECT * FROM agent_message WHERE conversation_id=? ORDER BY sequence_no", conversation);
        var beforeConversation = jdbc.queryForMap("SELECT * FROM agent_conversation WHERE id=?", conversation);
        assertEquals(load("current", anchor), load("current", anchor));
        assertEquals(beforeMessages, jdbc.queryForList("SELECT * FROM agent_message WHERE conversation_id=? ORDER BY sequence_no", conversation));
        assertEquals(beforeConversation, jdbc.queryForMap("SELECT * FROM agent_conversation WHERE id=?", conversation));
    }

    @Test
    void actualSqlHasBoundedProjectionAndRunsInOneThreeSecondReadOnlyTransaction() {
        message(conversation, "old", 1, "USER", "问题");
        message(conversation, "old", 2, "ASSISTANT", "回答");
        String anchor = message(conversation, "current", 3, "USER", "当前");
        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
        assertContents(load("current", anchor), "问题", "回答");
        assertEquals(3, probe.reads.size(), "只有归属检查、锚点、有限候选查询");
        var connection = probe.reads.getFirst().holder();
        assertNotNull(connection);
        for (var read : probe.reads) {
            assertTrue(read.active(), read.toString());
            assertTrue(read.readOnly(), read.toString());
            assertSame(connection, read.holder());
            assertNotNull(read.remainingMs());
            assertTrue(read.remainingMs() > 0 && read.remainingMs() <= 3000, read.toString());
            assertFalse(read.sql().contains("for update"));
        }
        String sql = probe.reads.getLast().sql();
        assertTrue(sql.endsWith(" limit 9"), sql);
        assertTrue(sql.contains("sequence_no < ?"), sql);
        assertTrue(sql.contains("order by sequence_no desc"), sql);
        assertTrue(sql.contains("conversation_id = ?"), sql);
        assertTrue(sql.contains("role in"), sql);
        String projection = sql.substring(0, sql.indexOf(" from "));
        assertTrue(projection.contains("content"), sql);
        for (String unnecessary : List.of("*", "content_json", "request_hash", "client_message_id")) {
            assertFalse(projection.contains(unnecessary), sql);
        }
        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
        assertFalse(TransactionSynchronizationManager.hasResource(probe.source));
    }

    private AgentHistoryWindow load(String run, String anchor) { return history.loadWindow(USER, conversation, run, anchor); }
    private void assertNotFound(Long user, String target, String run, String anchor) {
        var error = assertThrows(BusinessException.class, () -> history.loadWindow(user, target, run, anchor));
        assertEquals("RESOURCE_NOT_FOUND", error.getCode());
        assertEquals(HttpStatus.NOT_FOUND, error.getStatus());
    }
    private String newConversation(long user) {
        String id = "conv_history_" + UUID.randomUUID();
        jdbc.update("INSERT INTO agent_conversation(id,user_id,title) VALUES (?,?,'历史窗口隔离验收')", id, user);
        return id;
    }
    private String message(String target, String run, int sequence, String role, String content) {
        String id = "msg_" + UUID.randomUUID();
        jdbc.update("INSERT INTO agent_message(id,conversation_id,run_id,sequence_no,role,content) VALUES (?,?,?,?,?,?)",
                id, target, run, sequence, role, content);
        return id;
    }
    private void assertContents(AgentHistoryWindow window, String... contents) {
        assertEquals(List.of(contents), window.messages().stream().map(AgentChatMessage::content).toList());
    }

    private record Read(String sql, boolean active, boolean readOnly, Object holder, Long remainingMs) {}

    @Intercepts(@Signature(type = Executor.class, method = "query",
            args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}))
    static class HistorySqlProbe implements Interceptor {
        final DataSource source;
        final List<Read> reads = new ArrayList<>();
        HistorySqlProbe(DataSource source) { this.source = source; }
        @Override
        public Object intercept(Invocation invocation) throws Throwable {
            var statement = (MappedStatement) invocation.getArgs()[0];
            String sql = statement.getBoundSql(invocation.getArgs()[1]).getSql()
                    .replaceAll("\\s+", " ").strip().toLowerCase(Locale.ROOT);
            Object holder = TransactionSynchronizationManager.getResource(source);
            Long remaining = holder instanceof ConnectionHolder connection && connection.hasTimeout()
                    ? connection.getTimeToLiveInMillis() : null;
            reads.add(new Read(sql, TransactionSynchronizationManager.isActualTransactionActive(),
                    TransactionSynchronizationManager.isCurrentTransactionReadOnly(), holder, remaining));
            return invocation.proceed();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = AgentMessageMapper.class)
    @Import({AgentConversationHistoryLoader.class, AgentHistoryWindowPolicy.class})
    static class TestConfiguration {
        @Bean DataSource dataSource() { return new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()); }
        @Bean(initMethod = "migrate") Flyway flyway(DataSource source) { return Flyway.configure().dataSource(source).load(); }
        @Bean HistorySqlProbe historySqlProbe(DataSource source) { return new HistorySqlProbe(source); }
        @Bean SqlSessionFactory sqlSessionFactory(DataSource source, Flyway flyway, HistorySqlProbe probe) throws Exception {
            var jdbc = new JdbcTemplate(source);
            jdbc.update("INSERT INTO sys_user(id,account,password_hash,display_name) VALUES (?,'history_owner','unused','合成历史用户')", USER);
            jdbc.update("INSERT INTO sys_user(id,account,password_hash,display_name) VALUES (?,'history_other','unused','另一个合成用户')", OTHER_USER);
            var config = new MybatisConfiguration();
            config.setMapUnderscoreToCamelCase(true);
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(source); factory.setConfiguration(config); factory.setPlugins(probe);
            return factory.getObject();
        }
        @Bean PlatformTransactionManager transactionManager(DataSource source) { return new DataSourceTransactionManager(source); }
        @Bean JdbcTemplate jdbcTemplate(DataSource source) { return new JdbcTemplate(source); }
    }
}
