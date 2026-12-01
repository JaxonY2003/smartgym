package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import com.jaxon.smart_gym.agent.internal.dto.SendMessageRequest;
import com.jaxon.smart_gym.common.exception.BusinessException;
import tools.jackson.databind.json.JsonMapper;

/** 使用生产组件的 Spring 注入方式，不通过反射替它补依赖。无需数据库或模型。 */
@SpringJUnitConfig(AgentMessageRequestFingerprintTests.Config.class)
class AgentMessageRequestFingerprintTests {
    @Autowired AgentMessageRequestFingerprint fingerprint;

    @Test
    void revisionPlanAndVersionArePartOfBusinessIdempotency() {
        var original = fingerprint.hash(revisionRequest(101L, 3));
        assertEquals(original, fingerprint.hash(revisionRequest(101L, 3)));
        assertNotEquals(original, fingerprint.hash(revisionRequest(102L, 3)));
        assertNotEquals(original, fingerprint.hash(revisionRequest(101L, 4)));
        assertNotEquals(original, fingerprint.hash(request("正文", "id", context())));
    }

    @Test
    void invalidRevisionAndMixedOperationsAreRejected() {
        assertInvalid(revisionRequest(0L, 3));
        assertInvalid(revisionRequest(101L, 0));
        assertInvalid(new SendMessageRequest("正文", "id", new SendMessageRequest.MessageContext(
                "2026-11-18", "Asia/Shanghai", new SendMessageRequest.WorkoutAdjustmentRef(1L, 2L),
                new SendMessageRequest.WorkoutRevisionRef(101L, 3))));
    }

    private static SendMessageRequest revisionRequest(Long plan, Integer version) {
        return new SendMessageRequest("正文", "id", new SendMessageRequest.MessageContext(
                "2026-11-18", "Asia/Shanghai", null, new SendMessageRequest.WorkoutRevisionRef(plan, version)));
    }

    @Test
    void validRequestUsesInjectedJsonMapperAndHasStableHash() {
        var first = fingerprint.hash(request("正文", "client-1", context()));
        assertTrue(first.matches("[0-9a-f]{64}"));
        assertEquals(first, fingerprint.hash(request("正文", "client-1", context())));
    }

    @Test
    void contentAndClientIdUseDtoNormalization() {
        assertEquals(fingerprint.hash(request("正文", "client-1", context())),
                fingerprint.hash(request("  正文\n", " client-1 ", context())));
    }

    @Test
    void lookupKeyDoesNotChangeRequestBodyHash() {
        assertEquals(fingerprint.hash(request("正文", "first-key", context())),
                fingerprint.hash(request("正文", "second-key", context())));
    }

    @Test
    void differentBodyDateAndTimezoneHaveDifferentHashes() {
        var original = fingerprint.hash(request("正文", "id", context()));
        assertNotEquals(original, fingerprint.hash(request("另一正文", "id", context())));
        assertNotEquals(original, fingerprint.hash(request("正文", "id", new SendMessageRequest.MessageContext("2026-11-19", "Asia/Shanghai"))));
        assertNotEquals(original, fingerprint.hash(request("正文", "id", new SendMessageRequest.MessageContext("2026-11-18", "UTC"))));
    }

    @Test
    void absentContextIsStableAndDiffersFromExplicitContext() {
        var absent = fingerprint.hash(request("正文", "id", null));
        assertEquals(absent, fingerprint.hash(request("正文", "id", null)));
        assertNotEquals(absent, fingerprint.hash(request("正文", "id", context())));
    }

    @Test
    void missingRequestIsValidationError() { assertInvalid(null); }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\n\t"})
    void invalidContentIsRejected(String content) { assertInvalid(request(content, "id", null)); }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\n\t"})
    void invalidClientIdIsRejected(String id) { assertInvalid(request("正文", id, null)); }

    @Test
    void oversizedInputIsRejectedBeforeSerialization() {
        assertInvalid(request("x".repeat(10001), "id", null));
        assertInvalid(request("正文", "x".repeat(129), null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "2026-02-30", "bad-date"})
    void invalidDateIsRejected(String date) {
        assertInvalid(request("正文", "id", new SendMessageRequest.MessageContext(date, "Asia/Shanghai")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "Not/AZone"})
    void invalidTimezoneIsRejected(String timezone) {
        assertInvalid(request("正文", "id", new SendMessageRequest.MessageContext("2026-11-18", timezone)));
    }

    @Test
    void partialContextIsRejected() {
        assertInvalid(request("正文", "id", new SendMessageRequest.MessageContext(null, "UTC")));
        assertInvalid(request("正文", "id", new SendMessageRequest.MessageContext("2026-11-18", null)));
    }

    private SendMessageRequest request(String content, String id, SendMessageRequest.MessageContext context) {
        return new SendMessageRequest(content, id, context);
    }
    private SendMessageRequest.MessageContext context() {
        return new SendMessageRequest.MessageContext("2026-11-18", "Asia/Shanghai");
    }
    private void assertInvalid(SendMessageRequest request) {
        var error = assertThrows(BusinessException.class, () -> fingerprint.hash(request));
        assertEquals("VALIDATION_ERROR", error.getCode());
        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, error.getStatus());
    }
    @Configuration(proxyBeanMethods = false)
    @Import(AgentMessageRequestFingerprint.class)
    static class Config {
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
    }
}
