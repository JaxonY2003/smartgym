package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;

import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import com.jaxon.smart_gym.agent.internal.domain.AgentDraftType;
import com.jaxon.smart_gym.agent.internal.dto.ConfirmRunRequest;

import tools.jackson.databind.json.JsonMapper;

/** Confirmation request identity contract; no Spring, database or external model. */
class ConfirmationRequestFingerprintTests {
    private final ConfirmationRequestFingerprint fingerprint =
            new ConfirmationRequestFingerprint(JsonMapper.builder().build());

    @Test
    void scopeIsTheConcreteConfirmationUrl() {
        var prepared = fingerprint.prepare("run_test", request(true, "确认"));
        assertEquals("/api/v1/agent/runs/run_test/confirm", prepared.requestPath());
    }

    @Test
    void identicalRequestsHaveStableSha256Fingerprints() {
        var first = fingerprint.prepare("run_test", request(true, "确认"));
        var second = fingerprint.prepare("run_test", request(true, "确认"));
        assertEquals(first, second);
        assertTrue(first.requestHash().matches("[0-9a-f]{64}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"确认", "  确认  ", "\t确认\n"})
    void commentWhitespaceIsNormalizedForHashAndBusinessRequest(String comment) {
        var prepared = fingerprint.prepare("run_test", request(true, comment));
        assertEquals("确认", prepared.request().comment());
        assertEquals(fingerprint.prepare("run_test", request(true, "确认")).requestHash(), prepared.requestHash());
    }

    @Test
    void nullCommentRemainsDifferentFromEmptyComment() {
        var absent = fingerprint.prepare("run_test", request(true, null));
        var empty = fingerprint.prepare("run_test", request(true, ""));
        assertNull(absent.request().comment());
        assertEquals("", empty.request().comment());
        assertNotEquals(absent.requestHash(), empty.requestHash());
        assertEquals(empty.requestHash(), fingerprint.prepare("run_test", request(true, "  ")).requestHash());
    }

    @ParameterizedTest
    @MethodSource("differentRequests")
    void changingARelevantRequestValueChangesFingerprint(String run, ConfirmRunRequest request) {
        var original = fingerprint.prepare("run_test", request(true, "确认"));
        assertNotEquals(original.requestHash(), fingerprint.prepare(run, request).requestHash());
    }

    static Stream<Arguments> differentRequests() {
        return Stream.of(
                Arguments.of("run_other", request(true, "确认")),
                Arguments.of("run_test", request(false, "确认")),
                Arguments.of("run_test", request(true, "另一条备注")),
                Arguments.of("run_test", new ConfirmRunRequest(true, AgentDraftType.MEAL_PLAN, "确认")));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void missingRunIdIsRejected(String run) {
        assertThrows(IllegalArgumentException.class, () -> fingerprint.prepare(run, request(true, null)));
    }

    @Test
    void missingRequestIsRejected() {
        assertThrows(NullPointerException.class, () -> fingerprint.prepare("run_test", null));
    }

    @Test
    void missingAcceptedIsRejected() {
        assertThrows(NullPointerException.class, () ->
                fingerprint.prepare("run_test", new ConfirmRunRequest(null, AgentDraftType.WORKOUT_PLAN, null)));
    }

    @Test
    void missingDraftTypeIsRejected() {
        assertThrows(NullPointerException.class, () ->
                fingerprint.prepare("run_test", new ConfirmRunRequest(true, null, null)));
    }

    private static ConfirmRunRequest request(boolean accepted, String comment) {
        return new ConfirmRunRequest(accepted, AgentDraftType.WORKOUT_PLAN, comment);
    }
}
