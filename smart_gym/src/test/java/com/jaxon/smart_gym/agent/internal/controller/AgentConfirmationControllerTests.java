package com.jaxon.smart_gym.agent.internal.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.List;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.MethodValidationInterceptor;

import com.jaxon.smart_gym.agent.internal.domain.*;
import com.jaxon.smart_gym.agent.internal.dto.*;
import com.jaxon.smart_gym.agent.internal.service.AgentConfirmationService;
import com.jaxon.smart_gym.agent.internal.service.AgentConfirmationService.Outcome;
import com.jaxon.smart_gym.common.exception.*;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;

/** Isolated HTTP contract tests: synthetic JWT, no server/property changes, no external model. */
class AgentConfirmationControllerTests {
    static final String URL = "/api/v1/agent/runs/run_test/confirm";
    static final String ACCEPT = "{\"accepted\":true,\"draftType\":\"WORKOUT_PLAN\",\"comment\":\"确认\"}";
    AgentConfirmationService service;
    MockMvc mvc;
    ValidatorFactory validators;

    @BeforeEach
    void setUp() {
        service = mock(AgentConfirmationService.class);
        validators = Validation.buildDefaultValidatorFactory();
        // Match Boot's @Validated method interceptor for path and header constraints.
        var proxy = new ProxyFactory(new AgentConfirmationController(service));
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new MethodValidationInterceptor(validators));
        mvc = MockMvcBuilders.standaloneSetup(proxy.getProxy())
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        authenticate("1001");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        validators.close();
    }

    @Test
    void enabledControllerUsesJwtIdentityHeaderAndTrace() throws Exception {
        when(service.decide(eq(1001L), eq("run_test"), any(), eq("test-key"), eq("tr_http_test")))
                .thenReturn(new Outcome(HttpStatus.OK, "OK", "方案已保存", new ConfirmRunResponse(
                        "run_test", AgentRunStatus.CONFIRMED,
                        List.of(new ConfirmRunResponse.CreatedResource(AgentDraftType.WORKOUT_PLAN, 42L)))));
        mvc.perform(post(URL).header("Idempotency-Key", "test-key").header("X-Request-Id", "tr_http_test")
                        .contentType("application/json").content(ACCEPT))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.traceId").value("tr_http_test"))
                .andExpect(jsonPath("$.data.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.data.createdResources[0].id").value(42));
        var request = ArgumentCaptor.forClass(ConfirmRunRequest.class);
        verify(service).decide(eq(1001L), eq("run_test"), request.capture(), eq("test-key"), eq("tr_http_test"));
        assertEquals(Boolean.TRUE, request.getValue().accepted());
        assertEquals(AgentDraftType.WORKOUT_PLAN, request.getValue().draftType());
    }

    @Test
    void expiredOutcomeUses409WithCommittedStateInEnvelope() throws Exception {
        when(service.decide(anyLong(), anyString(), any(), anyString(), anyString()))
                .thenReturn(new Outcome(HttpStatus.CONFLICT, "AGENT_DRAFT_EXPIRED", "草稿已过期",
                        new ConfirmRunResponse("run_test", AgentRunStatus.COMPLETED, List.of())));
        mvc.perform(post(URL).header("Idempotency-Key", "key").contentType("application/json").content(ACCEPT))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("AGENT_DRAFT_EXPIRED"))
                .andExpect(jsonPath("$.data.status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.createdResources").isEmpty());
    }

    @Test
    void businessNotFoundKeepsCommonEnvelope() throws Exception {
        when(service.decide(anyLong(), anyString(), any(), anyString(), anyString()))
                .thenThrow(new BusinessException("RESOURCE_NOT_FOUND", "Agent Run 不存在", HttpStatus.NOT_FOUND));
        mvc.perform(post(URL).header("Idempotency-Key", "key").contentType("application/json").content(ACCEPT))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
    }

    @Test
    void missingIdempotencyHeaderIsClientErrorBeforeService() throws Exception {
        mvc.perform(post(URL).contentType("application/json").content(ACCEPT))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void blankIdempotencyHeaderIsValidationError(String key) throws Exception {
        mvc.perform(post(URL).header("Idempotency-Key", key).contentType("application/json").content(ACCEPT))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(service);
    }

    @Test
    void oversizedIdempotencyHeaderIsValidationError() throws Exception {
        mvc.perform(post(URL).header("Idempotency-Key", "a".repeat(129)).contentType("application/json").content(ACCEPT))
                .andExpect(status().isUnprocessableEntity());
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"accepted\":true}", "{\"draftType\":\"WORKOUT_PLAN\"}",
            "{\"accepted\":null,\"draftType\":\"WORKOUT_PLAN\"}"})
    void missingBodyFieldsAreValidationErrors(String body) throws Exception {
        mvc.perform(post(URL).header("Idempotency-Key", "key").contentType("application/json").content(body))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(service);
    }

    @Test
    void oversizedCommentIsValidationError() throws Exception {
        String body = "{\"accepted\":true,\"draftType\":\"WORKOUT_PLAN\",\"comment\":\"" + "字".repeat(1001) + "\"}";
        mvc.perform(post(URL).header("Idempotency-Key", "key").contentType("application/json").content(body))
                .andExpect(status().isUnprocessableEntity());
        verifyNoInteractions(service);
    }

    @Test
    void unknownDraftTypeIsMalformedRequest() throws Exception {
        mvc.perform(post(URL).header("Idempotency-Key", "key").contentType("application/json")
                        .content("{\"accepted\":true,\"draftType\":\"UNKNOWN\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-a-number", "9223372036854775808"})
    void invalidJwtSubjectIsUnauthorized(String subject) throws Exception {
        authenticate(subject);
        mvc.perform(post(URL).header("Idempotency-Key", "key").contentType("application/json").content(ACCEPT))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_TOKEN_INVALID"));
        verifyNoInteractions(service);
    }

    @Test
    void missingPrincipalIsUnauthorized() throws Exception {
        SecurityContextHolder.clearContext();
        mvc.perform(post(URL).header("Idempotency-Key", "key").contentType("application/json").content(ACCEPT))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"IDEMPOTENCY_KEY_REUSED", "IDEMPOTENCY_IN_PROGRESS"})
    void idempotencyConflictsKeep409AndCommonEnvelope(String code) throws Exception {
        when(service.decide(anyLong(), anyString(), any(), anyString(), anyString()))
                .thenThrow(new BusinessException(code, "幂等请求冲突", HttpStatus.CONFLICT));
        mvc.perform(post(URL).header("Idempotency-Key", "key").header("X-Request-Id", "tr_conflict")
                        .contentType("application/json").content(ACCEPT))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(code)).andExpect(jsonPath("$.traceId").value("tr_conflict"));
    }

    @Test
    void replayRebuildsEnvelopeWithCurrentRequestTrace() throws Exception {
        var outcome = new Outcome(HttpStatus.OK, "OK", "方案已保存", new ConfirmRunResponse(
                "run_test", AgentRunStatus.CONFIRMED,
                List.of(new ConfirmRunResponse.CreatedResource(AgentDraftType.WORKOUT_PLAN, 42L))));
        when(service.decide(anyLong(), anyString(), any(), anyString(), anyString())).thenReturn(outcome);
        for (String trace : List.of("tr_first", "tr_replay")) {
            mvc.perform(post(URL).header("Idempotency-Key", "key").header("X-Request-Id", trace)
                            .contentType("application/json").content(ACCEPT))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.traceId").value(trace))
                    .andExpect(jsonPath("$.timestamp").exists())
                    .andExpect(jsonPath("$.data.createdResources[0].id").value(42));
        }
    }

    @Test
    void httpEntryRequiresExplicitFeatureFlag() {
        var runner = new ApplicationContextRunner().withUserConfiguration(AgentConfirmationController.class)
                .withBean(AgentConfirmationService.class, () -> service);
        runner.run(context -> assertTrue(context.getBeansOfType(AgentConfirmationController.class).isEmpty()));
        runner.withPropertyValues("smartgym.agent.confirmation.enabled=false")
                .run(context -> assertTrue(context.getBeansOfType(AgentConfirmationController.class).isEmpty()));
        runner.withPropertyValues("smartgym.agent.confirmation.enabled=true")
                .run(context -> assertEquals(1, context.getBeansOfType(AgentConfirmationController.class).size()));
    }

    private void authenticate(String subject) {
        var jwt = Jwt.withTokenValue("synthetic-test-only").header("alg", "none").subject(subject).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }
}
