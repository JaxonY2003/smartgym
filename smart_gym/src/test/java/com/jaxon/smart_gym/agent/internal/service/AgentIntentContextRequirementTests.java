package com.jaxon.smart_gym.agent.internal.service;

import static com.jaxon.smart_gym.agent.internal.prompt.IntentPromptTestVersions.V1;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.http.HttpStatus;

import com.jaxon.smart_gym.agent.internal.domain.AgentIntent;
import com.jaxon.smart_gym.agent.internal.domain.AgentMessageRole;
import com.jaxon.smart_gym.agent.internal.domain.QaContextRequirement;
import com.jaxon.smart_gym.agent.internal.gateway.AgentModelGateway;
import com.jaxon.smart_gym.agent.internal.model.AgentChatMessage;
import com.jaxon.smart_gym.agent.internal.model.AgentIntentDecision;
import com.jaxon.smart_gym.agent.internal.model.AgentPrompt;
import com.jaxon.smart_gym.agent.internal.prompt.AgentIntentPromptBuilder;
import com.jaxon.smart_gym.common.exception.BusinessException;

import tools.jackson.databind.json.JsonMapper;

/** 分类器字段契约和真实结构化转换器；模型只返回指定结果，不测试模型语义准确率。 */
class AgentIntentContextRequirementTests {
    private final AgentModelGateway gateway = mock(AgentModelGateway.class);
    private final AgentIntentClassifier classifier = new AgentIntentClassifier(new AgentIntentPromptBuilder(tools.jackson.databind.json.JsonMapper.builder().build()), gateway);

    static Stream<AgentIntentDecision> validDecisions() {
        return Stream.concat(
                Stream.of(new AgentIntentDecision(AgentIntent.FITNESS_QA, false, null, QaContextRequirement.NONE),
                        new AgentIntentDecision(AgentIntent.FITNESS_QA, false, null, QaContextRequirement.USER_DATA),
                        new AgentIntentDecision(AgentIntent.FITNESS_QA, false, null, QaContextRequirement.RECENT_WORKOUTS),
                        new AgentIntentDecision(AgentIntent.FITNESS_QA, false, null, QaContextRequirement.USER_DATA_AND_RECENT_WORKOUTS),
                        new AgentIntentDecision(AgentIntent.AVOID_EXERCISE, false, null, null, "杠铃深蹲"),
                        new AgentIntentDecision(null, true, "你希望修改什么内容？", null)),
                Stream.of(AgentIntent.values()).filter(intent -> intent != AgentIntent.FITNESS_QA && intent != AgentIntent.AVOID_EXERCISE)
                        .map(intent -> new AgentIntentDecision(intent, false, null, null)));
    }

    @ParameterizedTest
    @MethodSource("validDecisions")
    void acceptsValidFieldCombinationsAndCallsExistingClassifierOnce(AgentIntentDecision decision) {
        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class))).thenReturn(decision);
        var history = List.of(new AgentChatMessage(AgentMessageRole.USER, "我在了解营养"));
        assertSame(decision, classifier.classify("那一个鸡蛋呢？", history, null, V1));
        var prompt = org.mockito.ArgumentCaptor.forClass(AgentPrompt.class);
        verify(gateway).generateStructured(prompt.capture(), eq(AgentIntentDecision.class));
        assertEquals("那一个鸡蛋呢？", prompt.getValue().userMessage());
        assertEquals(history, prompt.getValue().history());
        assertNull(prompt.getValue().context());
        verifyNoMoreInteractions(gateway);
    }

    static Stream<Arguments> invalidDecisions() {
        var malformed = Stream.of(
                Arguments.of("null result", null),
                Arguments.of("missing clarification flag", new AgentIntentDecision(AgentIntent.FITNESS_QA, null, null, QaContextRequirement.NONE)),
                Arguments.of("missing QA requirement", new AgentIntentDecision(AgentIntent.FITNESS_QA, false, null, null)),
                Arguments.of("missing intent", new AgentIntentDecision(null, false, null, null)),
                Arguments.of("unexpected question", new AgentIntentDecision(AgentIntent.FITNESS_QA, false, "追问", QaContextRequirement.NONE)),
                Arguments.of("empty question is not null", new AgentIntentDecision(AgentIntent.FITNESS_QA, false, "", QaContextRequirement.NONE)),
                Arguments.of("clarification has intent", new AgentIntentDecision(AgentIntent.WORKOUT_PLAN, true, "追问", null)),
                Arguments.of("clarification has no question", new AgentIntentDecision(null, true, null, null)),
                Arguments.of("clarification has empty question", new AgentIntentDecision(null, true, "", null)),
                Arguments.of("clarification has blank question", new AgentIntentDecision(null, true, " \n", null)));
        var extra = Stream.of(QaContextRequirement.values()).flatMap(requirement -> Stream.concat(
                Stream.of(Arguments.of("clarification with " + requirement, new AgentIntentDecision(null, true, "追问", requirement))),
                Stream.of(AgentIntent.values()).filter(intent -> intent != AgentIntent.FITNESS_QA)
                        .map(intent -> Arguments.of(intent + " with " + requirement,
                                new AgentIntentDecision(intent, false, null, requirement)))));
        return Stream.concat(malformed, extra);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidDecisions")
    void rejectsInvalidFieldCombinations(String label, AgentIntentDecision decision) {
        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class))).thenReturn(decision);
        var error = assertThrows(BusinessException.class, () -> classifier.classify("测试消息", List.of(), null, V1));
        assertEquals("AGENT_OUTPUT_INVALID", error.getCode());
        assertEquals(HttpStatus.BAD_GATEWAY, error.getStatus());
        assertEquals("模型返回的意图分类结果不合法，请稍后重试", error.getMessage());
        verify(gateway).generateStructured(any(), eq(AgentIntentDecision.class));
    }

    @ParameterizedTest
    @MethodSource("validDecisions")
    void productionConverterRoundTripsEveryLegalBranch(AgentIntentDecision decision) {
        var converter = new BeanOutputConverter<>(AgentIntentDecision.class);
        var mapper = JsonMapper.builder().build();
        String json = mapper.writeValueAsString(decision);
        assertEquals(decision, converter.convert(json));
    }

    @Test
    void schemaContainsExactlyFiveFieldsAndAllRequirementValues() {
        var schema = JsonMapper.builder().build().readTree(new BeanOutputConverter<>(AgentIntentDecision.class).getJsonSchema());
        assertEquals(Set.of("intent", "needsClarification", "clarificationQuestion", "qaContextRequirement", "exerciseName"),
                schema.get("properties").properties().stream().map(java.util.Map.Entry::getKey).collect(java.util.stream.Collectors.toSet()));
        String requirement = schema.get("properties").get("qaContextRequirement").toString();
        assertTrue(requirement.contains("NONE"), requirement);
        assertTrue(requirement.contains("USER_DATA"), requirement);
        assertTrue(requirement.contains("RECENT_WORKOUTS"), requirement);
        assertTrue(requirement.contains("USER_DATA_AND_RECENT_WORKOUTS"), requirement);
        assertFalse(schema.get("additionalProperties").asBoolean());
    }

    @Test
    void rejectsPreferenceFieldOnOneOffWorkout() {
        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class)))
                .thenReturn(new AgentIntentDecision(AgentIntent.WORKOUT_PLAN, false, null, null, "深蹲"));
        var error = assertThrows(BusinessException.class,
                () -> classifier.classify("安排今天的腿部训练，今天不要深蹲", List.of(), null, V1));
        assertEquals("AGENT_OUTPUT_INVALID", error.getCode());
    }

    @Test
    void missingRequirementInOldJsonCannotSilentlyBecomeNone() {
        var converter = new BeanOutputConverter<>(AgentIntentDecision.class);
        var decision = converter.convert("""
                {"intent":"FITNESS_QA","needsClarification":false,"clarificationQuestion":null}
                """);
        assertNull(decision.qaContextRequirement());
        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class))).thenReturn(decision);
        assertEquals("AGENT_OUTPUT_INVALID", assertThrows(BusinessException.class,
                () -> classifier.classify("一个鸡蛋多少热量？", List.of(), null, V1)).getCode());
    }

    @Test
    void unknownRequirementCannotEnterRoutingAsAnEnum() {
        var converter = new BeanOutputConverter<>(AgentIntentDecision.class);
        assertThrows(RuntimeException.class, () -> converter.convert("""
                {"intent":"FITNESS_QA","needsClarification":false,"clarificationQuestion":null,"qaContextRequirement":"AUTO"}
                """));
    }
}
