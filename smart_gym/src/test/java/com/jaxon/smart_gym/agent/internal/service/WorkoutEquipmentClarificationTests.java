package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.jaxon.smart_gym.agent.internal.domain.AgentMessageRole;
import com.jaxon.smart_gym.agent.internal.model.AgentChatMessage;
import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementPatch.EquipmentPreference;

class WorkoutEquipmentClarificationTests {

    @ParameterizedTest
    @ValueSource(strings = {
            "都可以", "都行", "两种都接受", "你安排", "由你安排", "有什么用什么",
            "徒手和器械可以结合", "可以结合", "徒手和器械都可以",
            "可以徒手也可以使用器械，可以结合", "  都可以！  "})
    void acceptsWholeFlexibleAnswersOnlyWithinEquipmentQuestion(String reply) {
        assertEquals(EquipmentPreference.ANY_AVAILABLE,
                WorkoutEquipmentClarification.resolveReply(reply, pending()).orElseThrow());
    }

    @ParameterizedTest
    @ValueSource(strings = {"只做徒手", "本次只做徒手训练", "徒手", "只用自重"})
    void preservesBodyweightChoice(String reply) {
        assertEquals(EquipmentPreference.BODYWEIGHT_ONLY,
                WorkoutEquipmentClarification.resolveReply(reply, pending()).orElseThrow());
    }

    @ParameterizedTest
    @ValueSource(strings = {"使用已保存的器械配置", "按我的器械配置", "按已保存器械配置"})
    void preservesProfileChoiceWithoutInventingConfiguration(String reply) {
        assertEquals(EquipmentPreference.PROFILE,
                WorkoutEquipmentClarification.resolveReply(reply, pending()).orElseThrow());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "都可以，但是只能用哑铃", "徒手和器械都可以，但不能用杠铃", "只用哑铃",
            "必须一半徒手一半器械", "徒手和器械结合", "别按我刚才说的都可以", "先不做计划，解释一下深蹲",
            "“都可以”是什么意思", "\"都可以\"", "都可以？", "都可以，时间只能二十分钟"})
    void neverStripsRestrictionsOrTaskChangesFromLongerMessages(String reply) {
        assertTrue(WorkoutEquipmentClarification.resolveReply(reply, pending()).isEmpty());
    }

    @ParameterizedTest
    @MethodSource("questions")
    void supportsBothPersistedLegacyQuestionsAndCurrentQuestions(String question) {
        var history = List.of(new AgentChatMessage(AgentMessageRole.ASSISTANT,
                WorkoutEquipmentClarification.PREFIX + question));
        assertEquals(EquipmentPreference.ANY_AVAILABLE,
                WorkoutEquipmentClarification.resolveReply("都可以", history).orElseThrow());
    }

    static Stream<Arguments> questions() {
        return Stream.of(
                "请明确本次只做徒手训练，还是使用已保存的器械配置。",
                "当前还没有器械配置，请先补充配置，或明确本次只做徒手训练。",
                WorkoutEquipmentClarification.RANGE_QUESTION,
                WorkoutEquipmentClarification.MISSING_CONFIGURATION_QUESTION,
                WorkoutEquipmentClarification.PROFILE_REQUIRED_QUESTION).map(Arguments::of);
    }

    @Test
    void noHistoryDoesNotGiveGlobalMeaningToFlexibleReply() {
        assertTrue(WorkoutEquipmentClarification.resolveReply("都可以", null).isEmpty());
        assertTrue(WorkoutEquipmentClarification.resolveReply("都可以", List.of()).isEmpty());
    }

    @Test
    void questionWithMultipleMissingFieldsCannotBeAnsweredByOneFlexibleReply() {
        var history = List.of(new AgentChatMessage(AgentMessageRole.ASSISTANT,
                WorkoutEquipmentClarification.PREFIX
                        + "请明确每周训练几天，需要为 1～7 天。\n"
                        + WorkoutEquipmentClarification.RANGE_QUESTION));
        assertTrue(WorkoutEquipmentClarification.resolveReply("都可以", history).isEmpty());
    }

    @Test
    void latestUserMessageOrUnrelatedAssistantMessageDoesNotReuseAnOlderQuestion() {
        var question = pending().getLast();
        assertTrue(WorkoutEquipmentClarification.resolveReply("都可以", List.of(question,
                new AgentChatMessage(AgentMessageRole.USER, "先回答其他问题"))).isEmpty());
        assertTrue(WorkoutEquipmentClarification.resolveReply("都可以", List.of(question,
                new AgentChatMessage(AgentMessageRole.ASSISTANT, "早餐选择鸡蛋还是牛奶？"))).isEmpty());
    }

    @Test
    void quotingAQuestionAsUserTextDoesNotCreateAnAssistantClarification() {
        var history = List.of(new AgentChatMessage(AgentMessageRole.USER, pending().getLast().content()));
        assertTrue(WorkoutEquipmentClarification.resolveReply("都可以", history).isEmpty());
    }

    private static List<AgentChatMessage> pending() {
        return List.of(new AgentChatMessage(AgentMessageRole.USER, "我想减脂，帮我制定一个冠军训练计划"),
                new AgentChatMessage(AgentMessageRole.ASSISTANT, WorkoutEquipmentClarification.PREFIX
                        + "请明确本次只做徒手训练，还是使用已保存的器械配置。"));
    }
}
