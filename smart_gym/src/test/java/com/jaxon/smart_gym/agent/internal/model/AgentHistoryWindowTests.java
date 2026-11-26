package com.jaxon.smart_gym.agent.internal.model;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import com.jaxon.smart_gym.agent.internal.domain.AgentMessageRole;

class AgentHistoryWindowTests {
    @Test
    void emptyWindowHasZeroCountsAndNoLimitFlags() {
        var window = AgentHistoryWindow.empty();
        assertAll(() -> assertTrue(window.messages().isEmpty()),
                () -> assertEquals(0, window.messageCount()),
                () -> assertEquals(0L, window.characterCount()),
                () -> assertEquals(0, window.candidateMessageCount()),
                () -> assertEquals(0, window.discardedMessageCount()),
                () -> assertFalse(window.candidateLimitReached()),
                () -> assertFalse(window.messageLimitReached()),
                () -> assertFalse(window.characterLimitReached()));
    }

    @Test
    void takesDefensiveCopyAndKeepsCountsInUtf16Units() {
        var source = new ArrayList<>(List.of(new AgentChatMessage(AgentMessageRole.USER, " 😀 "),
                new AgentChatMessage(AgentMessageRole.ASSISTANT, "答")));
        var window = new AgentHistoryWindow(source, 7, true, false, true);
        source.clear();
        assertEquals(2, window.messageCount());
        assertEquals(5L, window.characterCount());
        assertEquals(5, window.discardedMessageCount());
        assertTrue(window.candidateLimitReached());
        assertFalse(window.messageLimitReached());
        assertTrue(window.characterLimitReached());
        assertThrows(UnsupportedOperationException.class, () -> window.messages().add(
                new AgentChatMessage(AgentMessageRole.USER, "无法追加")));
    }

    @Test
    void rejectsImpossibleCandidateCounts() {
        assertThrows(IllegalArgumentException.class, () -> new AgentHistoryWindow(List.of(), -1, false, false, false));
        assertThrows(IllegalArgumentException.class, () -> new AgentHistoryWindow(
                List.of(new AgentChatMessage(AgentMessageRole.USER, "问")), 0, false, false, false));
    }

    @ParameterizedTest
    @EnumSource(value = AgentMessageRole.class, names = {"USER", "ASSISTANT"}, mode = EnumSource.Mode.EXCLUDE)
    void rejectsNonConversationRoles(AgentMessageRole role) {
        assertThrows(IllegalArgumentException.class, () -> window(new AgentChatMessage(role, "内部数据")));
    }

    @Test
    void rejectsNullRoleAndNullMessage() {
        assertThrows(IllegalArgumentException.class, () -> window(new AgentChatMessage(null, "问")));
        assertThrows(NullPointerException.class, () -> new AgentHistoryWindow(null, 0, false, false, false));
        assertThrows(NullPointerException.class, () -> new AgentHistoryWindow(Arrays.asList((AgentChatMessage) null), 1, false, false, false));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\n\t"})
    void rejectsBlankMessageContent(String content) {
        assertThrows(IllegalArgumentException.class, () -> window(new AgentChatMessage(AgentMessageRole.USER, content)));
    }

    private AgentHistoryWindow window(AgentChatMessage message) {
        return new AgentHistoryWindow(List.of(message), 1, false, false, false);
    }
}
