package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.jaxon.smart_gym.agent.internal.entity.AgentMessage;
import com.jaxon.smart_gym.agent.internal.model.AgentChatMessage;
import com.jaxon.smart_gym.agent.internal.model.AgentHistoryWindow;

/** 窗口必须保留完整问答及真实时序，且严格遵守有限扫描和文本预算。 */
class AgentHistoryWindowPolicyTests {
    @ParameterizedTest
    @MethodSource("invalidConfigurations")
    void rejectsInvalidConfiguration(int messages, int characters, int candidates) {
        assertThrows(IllegalArgumentException.class,
                () -> new AgentHistoryWindowPolicy(messages, characters, candidates));
    }

    static Stream<Arguments> invalidConfigurations() {
        return Stream.of(Arguments.of(1, 100, 80), Arguments.of(101, 100, 200),
                Arguments.of(2, 0, 80), Arguments.of(2, 200001, 80),
                Arguments.of(20, 100, 19), Arguments.of(20, 100, 201));
    }

    @ParameterizedTest
    @MethodSource("validConfigurations")
    void acceptsBoundaryConfiguration(int messages, int characters, int candidates) {
        assertEquals(candidates, new AgentHistoryWindowPolicy(messages, characters, candidates).candidateLimit());
    }

    static Stream<Arguments> validConfigurations() {
        return Stream.of(Arguments.of(2, 1, 2), Arguments.of(100, 200000, 200),
                Arguments.of(20, 12000, 80));
    }

    @Test
    void emptyConversationHasNoTruncation() {
        assertEquals(AgentHistoryWindow.empty(), policy(20, 12000, 80).select(List.of()));
    }

    @ParameterizedTest
    @ValueSource(ints = {4, 5})
    void messageBudgetKeepsTheLatestWholeTurns(int budget) {
        var window = policy(budget, 1000, 8).select(newest(
                message("a", 1, "USER", "旧问题"), message("a", 2, "ASSISTANT", "旧回答"),
                message("b", 3, "USER", "中问题"), message("b", 4, "ASSISTANT", "中回答"),
                message("c", 5, "USER", "新问题"), message("c", 6, "ASSISTANT", "新回答")));
        assertContents(window, "中问题", "中回答", "新问题", "新回答");
        assertEquals(6, window.candidateMessageCount());
        assertEquals(2, window.discardedMessageCount());
        assertTrue(window.messageLimitReached());
        assertFalse(window.characterLimitReached());
        assertFalse(window.candidateLimitReached());
    }

    @Test
    void exactMessageAndCharacterBudgetsDoNotClaimARejectedTurn() {
        var window = policy(2, 4, 2).select(newest(
                message("a", 1, "USER", "问问"), message("a", 2, "ASSISTANT", "答答")));
        assertContents(window, "问问", "答答");
        assertEquals(4, window.characterCount());
        assertFalse(window.messageLimitReached());
        assertFalse(window.characterLimitReached());
        assertFalse(window.candidateLimitReached());
    }

    @Test
    void characterBudgetRejectsAWholeTurnAndCountsUtf16WithoutTrimming() {
        var window = policy(4, 6, 8).select(newest(
                message("a", 1, "USER", "旧"), message("a", 2, "ASSISTANT", "答"),
                message("b", 3, "USER", " 😀 "), message("b", 4, "ASSISTANT", "好")));
        assertContents(window, " 😀 ", "好");
        assertEquals(5, window.characterCount(), "emoji 占两个 UTF-16 单位，首尾空格计入预算");
        assertTrue(window.characterLimitReached());
        assertFalse(window.messageLimitReached());
        assertEquals(2, window.discardedMessageCount());
    }

    @Test
    void marksBothBudgetsWhenTheSameTurnExceedsBoth() {
        var window = policy(2, 3, 8).select(newest(
                message("a", 1, "USER", "旧问"), message("a", 2, "ASSISTANT", "旧答"),
                message("b", 3, "USER", "新"), message("b", 4, "ASSISTANT", "答")));
        assertContents(window, "新", "答");
        assertTrue(window.messageLimitReached());
        assertTrue(window.characterLimitReached());
    }

    @Test
    void oversizedNewestTurnDoesNotFallBackToAnOlderShortTurn() {
        var window = policy(4, 5, 8).select(newest(
                message("a", 1, "USER", "问"), message("a", 2, "ASSISTANT", "答"),
                message("b", 3, "USER", "很长的问题"), message("b", 4, "ASSISTANT", "很长的回答")));
        assertContents(window);
        assertTrue(window.characterLimitReached());
        assertEquals(4, window.discardedMessageCount());
    }

    @Test
    void stopsAtTheFirstOverBudgetTurnInsteadOfJumpingToAnOlderSmallTurn() {
        var window = policy(6, 8, 8).select(newest(
                message("a", 1, "USER", "旧"), message("a", 2, "ASSISTANT", "答"),
                message("b", 3, "USER", "中间长问题"), message("b", 4, "ASSISTANT", "中间长回答"),
                message("c", 5, "USER", "新"), message("c", 6, "ASSISTANT", "答")));
        assertContents(window, "新", "答");
        assertTrue(window.characterLimitReached());
        assertEquals(4, window.discardedMessageCount());
    }

    @Test
    void interleavedRequestsNeverBorrowTheOtherRunsAnswer() {
        var window = policy(4, 100, 8).select(newest(
                message("a", 1, "USER", "A问题"), message("b", 2, "USER", "B问题"),
                message("a", 3, "ASSISTANT", "A回答")));
        assertContents(window, "A问题", "A回答");
        assertEquals(1, window.discardedMessageCount());
    }

    @Test
    void prioritizesLatestCompletionThenRestoresActualGlobalSequenceOrder() {
        var rows = newest(message("a", 1, "USER", "A问"), message("b", 2, "USER", "B问"),
                message("b", 3, "ASSISTANT", "B答"), message("a", 4, "ASSISTANT", "A答"));
        assertContents(policy(2, 100, 8).select(rows), "A问", "A答");
        assertContents(policy(4, 100, 8).select(rows), "A问", "B问", "B答", "A答");
    }

    @Test
    void invalidOrIncompleteTurnsDoNotPreventOlderCompleteTurnsFromBeingUsed() {
        var rows = newest(message("valid", 1, "USER", "完整问"), message("valid", 2, "ASSISTANT", "完整答"),
                message("partial", 3, "USER", "进行中"), message(null, 4, "ASSISTANT", "没有run"),
                message(" ", 5, "USER", "空run"));
        rows.addFirst(null);
        var window = policy(4, 100, 8).select(rows);
        assertContents(window, "完整问", "完整答");
        assertEquals(6, window.candidateMessageCount());
        assertEquals(4, window.discardedMessageCount());
        assertFalse(window.messageLimitReached());
        assertFalse(window.characterLimitReached());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("malformedTurns")
    void dropsTheEntireMalformedTurn(String description, List<AgentMessage> malformed) {
        var rows = new ArrayList<>(malformed);
        rows.add(message("valid", 1, "USER", "保留问"));
        rows.add(message("valid", 2, "ASSISTANT", "保留答"));
        rows.sort(Comparator.comparing(AgentMessage::getSequenceNo,
                Comparator.nullsLast(Comparator.reverseOrder())));
        var window = policy(4, 100, 8).select(rows);
        assertContents(window, "保留问", "保留答");
        assertEquals(malformed.size(), window.discardedMessageCount());
    }

    static Stream<Arguments> malformedTurns() {
        return Stream.of(
                Arguments.of("只有USER", List.of(message("bad", 3, "USER", "问"))),
                Arguments.of("只有ASSISTANT", List.of(message("bad", 3, "ASSISTANT", "答"))),
                Arguments.of("重复USER", List.of(message("bad", 3, "USER", "问"), message("bad", 4, "USER", "问2"))),
                Arguments.of("重复ASSISTANT", List.of(message("bad", 3, "ASSISTANT", "答"), message("bad", 4, "ASSISTANT", "答2"))),
                Arguments.of("三条同run", List.of(message("bad", 3, "USER", "问"), message("bad", 4, "ASSISTANT", "答"), message("bad", 5, "ASSISTANT", "答2"))),
                Arguments.of("未知角色", List.of(message("bad", 3, "USER", "问"), message("bad", 4, "TOOL", "工具返回"))),
                Arguments.of("null角色", List.of(message("bad", 3, "USER", "问"), message("bad", 4, null, "答"))),
                Arguments.of("空白内容", List.of(message("bad", 3, "USER", " \n"), message("bad", 4, "ASSISTANT", "答"))),
                Arguments.of("null内容", List.of(message("bad", 3, "USER", "问"), message("bad", 4, "ASSISTANT", null))),
                Arguments.of("序号缺失", List.of(message("bad", null, "USER", "问"), message("bad", 4, "ASSISTANT", "答"))),
                Arguments.of("序号为零", List.of(message("bad", 0, "USER", "问"), message("bad", 4, "ASSISTANT", "答"))),
                Arguments.of("负序号", List.of(message("bad", -1, "USER", "问"), message("bad", 4, "ASSISTANT", "答"))),
                Arguments.of("回答在提问之前", List.of(message("bad", 4, "USER", "问"), message("bad", 3, "ASSISTANT", "答"))),
                Arguments.of("相同序号", List.of(message("bad", 3, "USER", "问"), message("bad", 3, "ASSISTANT", "答"))));
    }

    @Test
    void lookaheadOnlyReportsMoreCandidatesAndCannotCompleteTheBoundaryTurn() {
        var window = policy(4, 100, 4).select(newest(
                message("a", 1, "USER", "边界问"), message("a", 2, "ASSISTANT", "边界答"),
                message("pending", 3, "USER", "未答"),
                message("b", 4, "USER", "新问"), message("b", 5, "ASSISTANT", "新答")));
        assertContents(window, "新问", "新答");
        assertEquals(4, window.candidateMessageCount(), "第5条仅用于探测，不能计入候选或参与配对");
        assertEquals(2, window.discardedMessageCount());
        assertTrue(window.candidateLimitReached());
        assertFalse(window.messageLimitReached());
        assertFalse(window.characterLimitReached());
    }

    @Test
    void doesNotReorderOrMutateInputAndReturnsAnImmutableSnapshot() {
        var rows = newest(message("a", 1, "USER", "原问题"), message("a", 2, "ASSISTANT", "原回答"));
        var original = List.copyOf(rows);
        var window = policy(2, 100, 4).select(rows);
        assertEquals(original, rows);
        rows.getLast().setContent("事后修改实体");
        rows.clear();
        assertContents(window, "原问题", "原回答");
        assertThrows(UnsupportedOperationException.class, () -> window.messages().clear());
    }

    private static AgentHistoryWindowPolicy policy(int messages, int characters, int candidates) {
        return new AgentHistoryWindowPolicy(messages, characters, candidates);
    }
    private static AgentMessage message(String run, Integer sequence, String role, String content) {
        var message = new AgentMessage();
        message.setRunId(run); message.setSequenceNo(sequence); message.setRole(role); message.setContent(content);
        return message;
    }
    private static List<AgentMessage> newest(AgentMessage... rows) {
        var result = new ArrayList<>(Arrays.asList(rows));
        result.sort(Comparator.comparingInt(AgentMessage::getSequenceNo).reversed());
        return result;
    }
    private static void assertContents(AgentHistoryWindow window, String... contents) {
        assertEquals(List.of(contents), window.messages().stream().map(AgentChatMessage::content).toList());
    }
}
