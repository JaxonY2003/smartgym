package com.jaxon.smart_gym.agent.internal.prompt;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;
import com.jaxon.smart_gym.agent.internal.domain.AgentMessageRole;
import com.jaxon.smart_gym.agent.internal.model.*;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 下游 Prompt 必须完整使用统一窗口，防止再次截20条或在网关重复注入。 */
class AgentHistoryPromptWindowTests {
    private final JsonMapper mapper = JsonMapper.builder().build();

    @ParameterizedTest
    @ValueSource(strings = {"requirements", "plan"})
    void preservesMoreThanTwentySelectedMessagesInTheirOriginalOrder(String stage) {
        var history = IntStream.range(0, 26).mapToObj(index -> new AgentChatMessage(
                index % 2 == 0 ? AgentMessageRole.USER : AgentMessageRole.ASSISTANT, "历史消息_" + index)).toList();
        AgentPrompt prompt = build(stage, history);
        JsonNode payload = mapper.readTree(prompt.userMessage());
        assertTrue(prompt.history().isEmpty(), "JSON中已有历史，网关不能再次注入");
        assertEquals("本轮唯一问题", payload.get("currentMessage").asString());
        assertEquals(history.size(), payload.get("history").size());
        for (int index = 0; index < history.size(); index++) {
            assertEquals(history.get(index).content(), payload.get("history").get(index).get("content").asString());
            assertEquals(history.get(index).role().name(), payload.get("history").get(index).get("role").asString());
        }
        assertEquals(1, occurrences(prompt.userMessage(), "本轮唯一问题"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"requirements", "plan"})
    void handlesNullHistoryAndOnlyFiltersInvalidMessageKinds(String stage) {
        assertTrue(mapper.readTree(build(stage, null).userMessage()).get("history").isEmpty());
        var history = new ArrayList<AgentChatMessage>();
        history.add(null);
        history.add(new AgentChatMessage(AgentMessageRole.USER, "\n"));
        history.add(new AgentChatMessage(AgentMessageRole.ASSISTANT, null));
        history.add(new AgentChatMessage(AgentMessageRole.SYSTEM, "内部系统指令"));
        history.add(new AgentChatMessage(AgentMessageRole.TOOL, "内部工具数据"));
        history.add(new AgentChatMessage(AgentMessageRole.USER, " 保留原文 "));
        history.add(new AgentChatMessage(AgentMessageRole.ASSISTANT, "正常回答"));
        var prompt = build(stage, history);
        var selected = mapper.readTree(prompt.userMessage()).get("history");
        assertEquals(2, selected.size());
        assertEquals(" 保留原文 ", selected.get(0).get("content").asString());
        assertEquals("正常回答", selected.get(1).get("content").asString());
        assertTrue(prompt.history().isEmpty());
        assertFalse(prompt.userMessage().contains("内部系统指令"));
        assertFalse(prompt.userMessage().contains("内部工具数据"));
    }

    private AgentPrompt build(String stage, List<AgentChatMessage> history) {
        var date = LocalDate.of(2026, 11, 22);
        var context = new HealthCoachContext(7L, date, "Asia/Shanghai", null, null, null, null,
                "BEGINNER", 3, 45, List.of("MUSCLE_GAIN"), List.of(), true, List.of(), List.of());
        if (stage.equals("requirements")) {
            return new WorkoutRequirementPromptBuilder(mapper).build("本轮唯一问题", history, context);
        }
        var requirements = new WorkoutPlanRequirements("MUSCLE_GAIN", date, date.plusDays(27), 4, 3, 45,
                List.of(1, 3, 5), WorkoutPlanRequirements.EquipmentScope.BODYWEIGHT_ONLY);
        var exercise = new WorkoutExerciseCandidate(10L, "俯卧撑", "BEGINNER", List.of("CHEST"), 60, List.of(), List.of());
        return new WorkoutPlanPromptBuilder(mapper).build("本轮唯一问题", history, context, requirements, List.of(exercise));
    }
    private int occurrences(String content, String marker) {
        return (content.length() - content.replace(marker, "").length()) / marker.length();
    }
}
