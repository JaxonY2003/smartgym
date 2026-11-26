package com.jaxon.smart_gym.agent.internal.prompt;

import static com.jaxon.smart_gym.agent.internal.prompt.IntentPromptTestVersions.V1;
import static org.junit.jupiter.api.Assertions.*;
import static com.jaxon.smart_gym.agent.internal.service.WorkoutTaskTestFixtures.*;

import java.util.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import com.jaxon.smart_gym.agent.internal.domain.AgentMessageRole;
import com.jaxon.smart_gym.agent.internal.model.*;
import tools.jackson.databind.json.JsonMapper;

class WorkoutTaskPromptTests {
    private final JsonMapper json = JsonMapper.builder().build();
    @Test void requirementPromptUsesSelectedHistoryOnceWithoutAnotherLimit() {
        var history = IntStream.range(0,26).mapToObj(i -> new AgentChatMessage(i%2==0 ? AgentMessageRole.USER
                : AgentMessageRole.ASSISTANT,"唯一历史"+i)).toList();
        var prompt = new WorkoutRequirementPromptBuilder(json).buildForTask("本轮唯一输入",history,profile(),state(fullPatch()));
        var data = json.readTree(prompt.userMessage());
        assertEquals(26,data.path("history").size());
        assertEquals("唯一历史25",data.path("history").get(25).path("content").asText());
        assertTrue(prompt.history().isEmpty());
        assertEquals("本轮唯一输入",data.path("currentMessage").asText());
        assertEquals(DATE.toString(),data.path("currentDate").asText());
        assertEquals("Asia/Shanghai",data.path("timezone").asText());
        assertEquals("FAT_LOSS",data.path("previousTask").path("explicit").path("goal").asText());
        assertFalse(prompt.userMessage().contains("run_previous"));
        assertFalse(data.has("userProfile"));
    }
    @Test void firstTurnHasExplicitNullPreviousTaskAndFiltersInvalidHistory() {
        var history = Arrays.asList(null,new AgentChatMessage(AgentMessageRole.USER," "),
                new AgentChatMessage(AgentMessageRole.ASSISTANT,"有效历史"));
        var prompt = new WorkoutRequirementPromptBuilder(json).buildForTask("本轮",history,profile(),null);
        var data = json.readTree(prompt.userMessage());
        assertTrue(data.path("previousTask").isNull());
        assertEquals(1,data.path("history").size());
    }
    @Test void intentHintDoesNotRewriteCurrentMessageOrAttachProfile() {
        String question = "一个鸡蛋多少热量？";
        var prompt = new AgentIntentPromptBuilder(json).build(question, List.of(), state(fullPatch()), V1);
        assertEquals(question,prompt.userMessage());
        assertNull(prompt.context());
        String system = prompt.systemPrompt();
        assertTrue(system.contains("FITNESS_QA / NONE"));
        assertTrue(system.contains("以当前问题为准"));
        int start=system.indexOf("<workout_task_data>")+"<workout_task_data>".length();
        int end=system.indexOf("</workout_task_data>");
        var hint=json.readTree(system.substring(start,end));
        assertEquals("WORKOUT_PLAN",hint.path("taskType").asText());
        assertFalse(hint.has("sources"));
        assertFalse(system.contains("run_previous"));
    }
    @Test void intentPromptOmitsTaskSectionWithoutActiveTask() {
        var builder=new AgentIntentPromptBuilder(json);
        assertFalse(builder.build("问题", List.of(), null, V1).systemPrompt().contains("<workout_task_data>"));
    }
}
