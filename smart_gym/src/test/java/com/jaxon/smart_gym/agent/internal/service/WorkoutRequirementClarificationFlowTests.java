package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.ai.converter.BeanOutputConverter;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;
import com.jaxon.smart_gym.agent.internal.domain.AgentMessageRole;
import com.jaxon.smart_gym.agent.internal.gateway.AgentModelGateway;
import com.jaxon.smart_gym.agent.internal.model.*;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements.EquipmentScope;
import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementPatch.EquipmentPreference;
import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementPatch.Field;
import com.jaxon.smart_gym.agent.internal.prompt.WorkoutRequirementPromptBuilder;
import com.jaxon.smart_gym.common.exception.BusinessException;

import reactor.core.publisher.Flux;
import tools.jackson.databind.json.JsonMapper;

/** 真实提取入口与合并流程；网关固定返回值，不连接模型或开发库。 */
class WorkoutRequirementClarificationFlowTests {

    private final FakeGateway gateway = new FakeGateway();
    private final WorkoutPlanRequirementsResolver resolver = new WorkoutPlanRequirementsResolver(
            new WorkoutRequirementPromptBuilder(JsonMapper.builder().build()), gateway);

    @ParameterizedTest
    @ValueSource(strings = {"都可以", "可以徒手也可以使用器械，可以结合"})
    void screenshotRepliesResolveEvenIfModelRepeatsOldEquipmentAmbiguity(String reply) {
        gateway.output = ambiguousEquipment();
        var result = resolver.resolve(reply, screenshotHistory(), context(true));

        assertTrue(result.ready());
        assertEquals("FAT_LOSS", result.requirements().goal());
        assertEquals(EquipmentScope.PROFILE, result.requirements().equipmentScope());
        assertTrue(result.missingFields().isEmpty());
        assertEquals(1, gateway.calls);
        assertTrue(gateway.lastPrompt.userMessage().contains(reply));
        assertTrue(gateway.lastPrompt.userMessage().contains("history"));
    }

    @Test
    void firstQuestionAndFlexibleReplyContinueWithoutEquipmentConfiguration() {
        var history = new ArrayList<AgentChatMessage>();
        String initial = "我想减脂，帮我制定一个训练计划";
        gateway.output = new WorkoutRequirementExtraction(patch("FAT_LOSS", null, List.of()),
                patch(null, null, List.of()));
        var question = resolver.resolve(initial, history, context(false));
        assertFalse(question.ready());
        assertEquals(List.of("equipmentScope"), question.missingFields());
        history.add(new AgentChatMessage(AgentMessageRole.USER, initial));
        history.add(new AgentChatMessage(AgentMessageRole.ASSISTANT, question.clarificationQuestion()));

        gateway.output = ambiguousEquipment();
        var result = resolver.resolve("都可以", history, context(false));

        assertTrue(result.ready());
        assertEquals("FAT_LOSS", result.requirements().goal());
        assertEquals(EquipmentScope.BODYWEIGHT_ONLY, result.requirements().equipmentScope());
        assertTrue(result.assumptions().stream().anyMatch(value -> value.contains("先按徒手安排")));
    }

    @Test
    void equipmentReplyCannotResolveOtherMissingFields() {
        gateway.output = new WorkoutRequirementExtraction(
                patch(null, null, List.of(Field.EQUIPMENT_SCOPE, Field.MAX_SESSION_MINUTES)),
                patch("FAT_LOSS", null, List.of(Field.EQUIPMENT_SCOPE)));
        var result = resolver.resolve("都可以", screenshotHistory(), context(true));

        assertFalse(result.ready());
        assertEquals(List.of("maxSessionMinutes"), result.missingFields());
    }

    @ParameterizedTest
    @ValueSource(strings = {"只做徒手", "按我的器械配置"})
    void explicitAnswersOverrideHistoricalFlexibility(String reply) {
        gateway.output = new WorkoutRequirementExtraction(patch(null, null, List.of(Field.EQUIPMENT_SCOPE)),
                patch("FAT_LOSS", EquipmentPreference.ANY_AVAILABLE, List.of()));
        var result = resolver.resolve(reply, screenshotHistory(), context(true));

        assertTrue(result.ready());
        assertEquals(reply.equals("只做徒手") ? EquipmentScope.BODYWEIGHT_ONLY : EquipmentScope.PROFILE,
                result.requirements().equipmentScope());
    }

    @Test
    void profileReplyWithoutConfigurationAsksForRealEquipmentInsteadOfSilentlyUsingBodyweight() {
        gateway.output = ambiguousEquipment();
        var result = resolver.resolve("按我的器械配置", screenshotHistory(), context(false));

        assertFalse(result.ready());
        assertEquals(List.of("equipmentScope"), result.missingFields());
        assertTrue(result.clarificationQuestion().contains("填写器械和数量"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"都可以，但是只能用哑铃", "徒手和器械都可以，但不能用杠铃"})
    void extraRestrictionsAreNotConvertedIntoFlexiblePreference(String reply) {
        gateway.output = ambiguousEquipment();
        var result = resolver.resolve(reply, screenshotHistory(), context(true));

        assertFalse(result.ready());
        assertEquals(List.of("equipmentScope"), result.missingFields());
    }

    @Test
    void unrelatedClarificationDoesNotOverrideModelInterpretation() {
        gateway.output = ambiguousEquipment();
        var history = List.of(new AgentChatMessage(AgentMessageRole.ASSISTANT, "每周练三天还是五天？"));
        var result = resolver.resolve("都可以", history, context(true));

        assertFalse(result.ready());
        assertEquals(List.of("equipmentScope"), result.missingFields());
    }

    @Test
    void invalidModelOutputIsNotHiddenByRecognizedReply() {
        gateway.output = null;
        var error = assertThrows(BusinessException.class,
                () -> resolver.resolve("都可以", screenshotHistory(), context(true)));
        assertEquals("AGENT_OUTPUT_INVALID", error.getCode());
    }

    @Test
    void modelFailuresStillPropagate() {
        gateway.failure = new BusinessException("AGENT_MODEL_UNAVAILABLE", "模拟模型不可用");
        var error = assertThrows(BusinessException.class,
                () -> resolver.resolve("都可以", screenshotHistory(), context(true)));
        assertSame(gateway.failure, error);
    }

    @Test
    void newStructuredExtractionContractRoundTripsThroughJson() {
        var json = JsonMapper.builder().build();
        var extraction = new WorkoutRequirementExtraction(patch(null, EquipmentPreference.ANY_AVAILABLE, List.of()),
                patch("FAT_LOSS", null, List.of()));
        var encoded = json.writeValueAsString(extraction);
        var decoded = json.readValue(encoded, WorkoutRequirementExtraction.class);
        assertEquals(extraction, decoded);
        // 使用生产网关相同的转换器验证模型实际收到的 schema 和回包转换。
        var converter = new BeanOutputConverter<>(WorkoutRequirementExtraction.class);
        assertEquals(extraction, converter.convert(encoded));
        assertTrue(converter.getFormat().contains("ANY_AVAILABLE"));
        assertTrue(converter.getFormat().contains("equipmentPreference"));
        assertFalse(converter.getFormat().contains("bodyweightOnly"));
        assertTrue(encoded.contains("\"equipmentPreference\":\"ANY_AVAILABLE\""));
        assertFalse(encoded.contains("bodyweightOnly"));
    }

    private static List<AgentChatMessage> screenshotHistory() {
        String oldQuestion = WorkoutEquipmentClarification.PREFIX
                + "请明确本次只做徒手训练，还是使用已保存的器械配置。";
        return List.of(new AgentChatMessage(AgentMessageRole.USER, "我想减脂，帮我制定一个冠军训练计划"),
                new AgentChatMessage(AgentMessageRole.ASSISTANT, oldQuestion),
                new AgentChatMessage(AgentMessageRole.USER, "都可以"),
                new AgentChatMessage(AgentMessageRole.ASSISTANT, oldQuestion));
    }

    private static WorkoutRequirementExtraction ambiguousEquipment() {
        return new WorkoutRequirementExtraction(patch(null, null, List.of(Field.EQUIPMENT_SCOPE)),
                patch("FAT_LOSS", null, List.of(Field.EQUIPMENT_SCOPE)));
    }

    private static WorkoutRequirementPatch patch(String goal, EquipmentPreference preference, List<Field> missing) {
        return new WorkoutRequirementPatch(goal, null, null, null, null, null, preference, missing);
    }

    private static HealthCoachContext context(boolean configured) {
        return new HealthCoachContext(7L, LocalDate.of(2026, 11, 20), "Asia/Shanghai", null, null, null, null,
                "BEGINNER", 3, 45, List.of("MUSCLE_GAIN"), List.of(), configured,
                configured ? List.of(new HealthCoachContext.EquipmentSnapshot(2L, "哑铃", 2)) : List.of(), List.of());
    }

    private static final class FakeGateway implements AgentModelGateway {
        private WorkoutRequirementExtraction output;
        private BusinessException failure;
        private AgentPrompt lastPrompt;
        private int calls;

        @Override
        public <T> T generateStructured(AgentPrompt prompt, Class<T> responseType) {
            assertEquals(WorkoutRequirementExtraction.class, responseType);
            calls++;
            lastPrompt = prompt;
            if (failure != null) {
                throw failure;
            }
            return responseType.cast(output);
        }

        @Override
        public Flux<AgentModelChunk> stream(AgentPrompt prompt) {
            throw new AssertionError("需求解析不得调用流式生成");
        }
    }
}
