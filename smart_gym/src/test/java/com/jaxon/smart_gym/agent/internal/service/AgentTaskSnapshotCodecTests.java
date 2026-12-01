package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import com.jaxon.smart_gym.agent.internal.dto.SendMessageRequest;
import com.jaxon.smart_gym.common.exception.BusinessException;
import tools.jackson.databind.json.JsonMapper;

class AgentTaskSnapshotCodecTests {
    private final JsonMapper json = JsonMapper.builder().build();
    private final AgentTaskSnapshotCodec codec = codecAt("2026-11-20T23:59:59Z");

    @Test
    void missingContextFreezesReceiptDateAcrossRestartAndMidnight() {
        var original = new SendMessageRequest("训练计划", "frozen-id", null);
        var saved = codec.encode(original);
        var restored = codecAt("2026-11-21T04:00:00Z").restore(saved);
        assertEquals("2026-11-20", restored.context().date());
        assertEquals("UTC", restored.context().timezone());
        assertEquals(original.content(), restored.content());
        assertEquals(original.clientMessageId(), restored.clientMessageId());
        assertNull(json.readValue(saved, AgentTaskSnapshotCodec.Snapshot.class).original().context());
    }

    @Test
    void explicitContextRoundTripsWithoutReplacingDateWithTimezone() {
        var original = new SendMessageRequest("训练计划", "explicit-id",
                new SendMessageRequest.MessageContext("2026-11-22", "Asia/Shanghai"));
        assertEquals(original, codec.restore(codec.encode(original)));
    }

    @Test
    void revisionContextSurvivesBackgroundRecoveryAndMidnight() {
        var original = new SendMessageRequest("周五", "revision-id",
                new SendMessageRequest.MessageContext("2026-11-27", "Asia/Shanghai", null,
                        new SendMessageRequest.WorkoutRevisionRef(101L, 3)));
        assertEquals(original, codecAt("2026-11-28T12:00:00Z").restore(codec.encode(original)));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"not-json", "null", "{}", "{\"version\":2}", "[]"})
    void corruptOrUnsupportedSnapshotHasStableErrorCode(String snapshot) {
        assertInvalid(snapshot);
    }

    @Test
    void originalContextMustMatchFrozenContext() {
        var original = new SendMessageRequest("训练计划", "id",
                new SendMessageRequest.MessageContext("2026-11-20", "Asia/Shanghai"));
        assertInvalid(json.writeValueAsString(new AgentTaskSnapshotCodec.Snapshot(
                1, original, "2026-11-21", "Asia/Shanghai")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "2026-99-99"})
    void invalidEffectiveDateIsNotRestored(String date) {
        assertInvalid(json.writeValueAsString(new AgentTaskSnapshotCodec.Snapshot(
                1, new SendMessageRequest("计划", "id", null), date, "UTC")));
    }

    @Test
    void unsupportedVersionWithOtherwiseValidPayloadIsRejected() {
        assertInvalid(json.writeValueAsString(new AgentTaskSnapshotCodec.Snapshot(
                2, new SendMessageRequest("计划", "id", null), "2026-11-20", "UTC")));
    }

    @Test
    void invalidTimezoneIsNotRestored() {
        assertInvalid(json.writeValueAsString(new AgentTaskSnapshotCodec.Snapshot(
                1, new SendMessageRequest("计划", "id", null), "2026-11-20", "Mars/Base")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "bad-content", "bad-id"})
    void invalidOriginalRequestIsNotRestored(String kind) {
        var request = new SendMessageRequest(
                kind.equals("bad-content") ? "x".repeat(10001) : kind,
                kind.equals("bad-id") ? "x".repeat(129) : "id", null);
        assertInvalid(json.writeValueAsString(new AgentTaskSnapshotCodec.Snapshot(
                1, request, "2026-11-20", "UTC")));
    }

    private AgentTaskSnapshotCodec codecAt(String instant) {
        return new AgentTaskSnapshotCodec(json, Clock.fixed(Instant.parse(instant), ZoneOffset.UTC));
    }

    private void assertInvalid(String snapshot) {
        var error = assertThrows(BusinessException.class, () -> codec.restore(snapshot));
        assertEquals("AGENT_TASK_PAYLOAD_INVALID", error.getCode());
        assertEquals(500, error.getStatus().value());
    }
}
