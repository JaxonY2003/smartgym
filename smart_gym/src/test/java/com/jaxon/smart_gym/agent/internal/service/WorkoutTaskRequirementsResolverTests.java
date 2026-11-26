package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;
import static com.jaxon.smart_gym.agent.internal.service.WorkoutTaskTestFixtures.*;

import java.time.LocalDate;
import java.util.*;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;

import com.jaxon.smart_gym.agent.internal.domain.AgentMessageRole;
import com.jaxon.smart_gym.agent.internal.gateway.AgentModelGateway;
import com.jaxon.smart_gym.agent.internal.model.*;
import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementPatch.*;
import com.jaxon.smart_gym.agent.internal.prompt.WorkoutRequirementPromptBuilder;
import com.jaxon.smart_gym.common.exception.BusinessException;

import reactor.core.publisher.Flux;
import tools.jackson.databind.json.JsonMapper;

class WorkoutTaskRequirementsResolverTests {
    private final Gateway gateway = new Gateway();
    private final WorkoutPlanRequirementsResolver resolver = new WorkoutPlanRequirementsResolver(
            new WorkoutRequirementPromptBuilder(JsonMapper.builder().build()), gateway);
    private WorkoutRequirementPatch base() {
        return patch(Map.of(Field.GOAL, "FAT_LOSS", Field.TRAINING_DAYS_PER_WEEK, 5,
                Field.MAX_SESSION_MINUTES, 30, Field.EQUIPMENT_SCOPE, EquipmentPreference.BODYWEIGHT_ONLY));
    }
    private WorkoutTaskState.Turn resolve(String content, WorkoutTaskState previous, WorkoutRequirementPatch current) {
        gateway.output = new WorkoutTaskState.Extraction(WorkoutTaskState.Action.CONTINUE, null, current);
        return resolver.resolveTask(content, List.of(), profile(), context(previous));
    }
    @Test void emptyHistoryStillRetainsOldConditionsAndAppliesCurrentChange() {
        var turn = resolve("那就每周三天吧", state(base()), patch(Map.of(Field.TRAINING_DAYS_PER_WEEK, 3)));
        assertTrue(turn.resolution().ready());
        var requirements = turn.resolution().requirements();
        assertEquals("FAT_LOSS", requirements.goal());
        assertEquals(3, requirements.trainingDaysPerWeek());
        assertEquals(30, requirements.maxSessionMinutes());
        assertEquals(WorkoutPlanRequirements.EquipmentScope.BODYWEIGHT_ONLY, requirements.equipmentScope());
        assertEquals("run_previous", turn.update().next().sources().get(Field.GOAL).runId());
        assertEquals("run_current", turn.update().next().sources().get(Field.TRAINING_DAYS_PER_WEEK).runId());
        assertEquals(1, gateway.calls);
    }
    @ParameterizedTest @EnumSource(Field.class)
    void unresolvedFieldBlocksOldValueProfileAndDefaults(Field field) {
        var turn = resolve("这个条件还不确定", state(fullPatch()), patch(Map.of(), field));
        assertFalse(turn.resolution().ready());
        assertTrue(turn.resolution().missingFields().contains(field.key()));
        assertNull(WorkoutTaskState.value(turn.update().next().explicit(), field));
        assertEquals(WorkoutTaskState.Phase.COLLECTING, turn.update().next().phase());
        assertEquals(turn.resolution().clarificationQuestion(), turn.update().next().lastQuestion());
    }
    @Test void profileAndDefaultValuesNeverBecomeExplicitFacts() {
        var turn = resolve("帮我制定训练计划", null, WorkoutTaskState.emptyPatch());
        assertTrue(turn.resolution().ready());
        assertEquals(4, turn.resolution().requirements().durationWeeks());
        assertEquals(5, turn.resolution().requirements().trainingDaysPerWeek());
        assertEquals(WorkoutTaskState.emptyPatch(), turn.update().next().explicit());
        assertTrue(turn.update().next().sources().isEmpty());
        assertNull(turn.update().next().lastQuestion());
    }
    @Test void weekdayDerivedCountRemainsCorrectOnFollowingTurn() {
        var first = resolve("改成周一三五", state(base()), patch(Map.of(Field.TRAINING_WEEKDAYS, List.of(1,3,5))));
        assertEquals(3, first.resolution().requirements().trainingDaysPerWeek());
        assertNull(first.update().next().explicit().trainingDaysPerWeek());
        var second = resolve("就这样安排", first.update().next(), WorkoutTaskState.emptyPatch());
        assertTrue(second.resolution().ready());
        assertEquals(3, second.resolution().requirements().trainingDaysPerWeek());
    }
    @Test void explicitlyInconsistentWeekdaysAndCountAskForClarification() {
        var turn = resolve("改成每周五天，周一三五", state(base()),
                patch(Map.of(Field.TRAINING_DAYS_PER_WEEK, 5, Field.TRAINING_WEEKDAYS, List.of(1,3,5))));
        assertFalse(turn.resolution().ready());
        assertTrue(turn.resolution().missingFields().contains("trainingWeekdays"));
    }
    @ParameterizedTest @MethodSource("relativeDates")
    void currentRelativeDateIsNormalizedOnce(String text, LocalDate expected) {
        var first = resolve("开始时间" + text, state(base()), patch(Map.of(Field.STARTS_ON, text)));
        assertEquals(expected.toString(), first.update().next().explicit().startsOnText());
        assertEquals(DATE, first.update().next().sources().get(Field.STARTS_ON).referenceDate());
        gateway.output = new WorkoutTaskState.Extraction(WorkoutTaskState.Action.CONTINUE, null, WorkoutTaskState.emptyPatch());
        var second = resolver.resolveTask("继续", List.of(), profile(USER, DATE.plusDays(1)), context(first.update().next()));
        assertEquals(expected.toString(), second.update().next().explicit().startsOnText());
    }
    static Stream<Arguments> relativeDates() {
        return Stream.of(Arguments.of("明天", DATE.plusDays(1)), Arguments.of("后天", DATE.plusDays(2)),
                Arguments.of("下周一", LocalDate.of(2026,11,30)), Arguments.of("本周五", LocalDate.of(2026,11,27)));
    }
    @ParameterizedTest @ValueSource(strings = {"2026-02-30", "未来某天", "999999999999-01-01"})
    void invalidCurrentDateBecomesUnresolvedInsteadOfReusingOldDate(String text) {
        var turn = resolve("开始日期" + text, state(fullPatch()), patch(Map.of(Field.STARTS_ON, text)));
        assertFalse(turn.resolution().ready());
        assertNull(turn.update().next().explicit().startsOnText());
        assertTrue(turn.update().next().explicit().unresolvedFields().contains(Field.STARTS_ON));
    }
    @Test void savedPastDateIsNotSilentlyReinterpretedAsToday() {
        var previous = state(patch(Map.of(Field.STARTS_ON, DATE.minusDays(1).toString())));
        var turn = resolve("继续", previous, WorkoutTaskState.emptyPatch());
        assertFalse(turn.resolution().ready());
        assertTrue(turn.resolution().missingFields().contains("startsOn"));
        assertEquals(DATE.minusDays(1).toString(), turn.update().next().explicit().startsOnText());
    }
    @Test void exactEquipmentReplyUsesPersistedServerQuestionBeyondHistoryWindow() {
        var previous = state(patch(Map.of(Field.GOAL,"FAT_LOSS",Field.MAX_SESSION_MINUTES,30),Field.EQUIPMENT_SCOPE),
                List.of("equipmentScope"), WorkoutEquipmentClarification.PREFIX + WorkoutEquipmentClarification.RANGE_QUESTION);
        var turn = resolve("都可以", previous, patch(Map.of(), Field.EQUIPMENT_SCOPE));
        assertTrue(turn.resolution().ready());
        assertEquals(EquipmentPreference.ANY_AVAILABLE, turn.update().next().explicit().equipmentPreference());
        assertFalse(turn.update().next().explicit().unresolvedFields().contains(Field.EQUIPMENT_SCOPE));
    }
    @Test void readyStateDoesNotResurrectHistoricalEquipmentQuestion() {
        gateway.output = new WorkoutTaskState.Extraction(WorkoutTaskState.Action.CONTINUE, null, WorkoutTaskState.emptyPatch());
        var turn = resolver.resolveTask("都可以", List.of(new AgentChatMessage(AgentMessageRole.ASSISTANT,
                WorkoutEquipmentClarification.PREFIX + WorkoutEquipmentClarification.RANGE_QUESTION)), profile(), context(state(fullPatch())));
        assertEquals(EquipmentPreference.BODYWEIGHT_ONLY, turn.update().next().explicit().equipmentPreference());
    }
    @Test void restartDropsPreviousStateAndOldSingleQuestion() {
        String message = "重新开始，之前条件不要了，改为塑形";
        gateway.output = new WorkoutTaskState.Extraction(WorkoutTaskState.Action.RESTART, "之前条件不要了",
                patch(Map.of(Field.GOAL,"BODY_SHAPING")));
        var previous = state(fullPatch());
        var turn = resolver.resolveTask(message, List.of(), profile(), context(previous));
        assertNotEquals(previous.taskId(), turn.update().next().taskId());
        assertNull(turn.update().next().explicit().maxSessionMinutes());
        assertEquals(60, turn.resolution().requirements().maxSessionMinutes());
        assertEquals("BODY_SHAPING", turn.resolution().requirements().goal());
    }
    @ParameterizedTest @MethodSource("badExtractions")
    void malformedModelOutputFailsBeforeProducingUpdate(WorkoutTaskState.Extraction extraction) {
        gateway.output = extraction;
        var error = assertThrows(BusinessException.class, () -> resolver.resolveTask("当前消息",List.of(),profile(),context(null)));
        assertEquals("AGENT_OUTPUT_INVALID",error.getCode());
    }
    static Stream<Arguments> badExtractions() {
        return Stream.of(Arguments.of((Object)null), Arguments.of(new WorkoutTaskState.Extraction(null,null,WorkoutTaskState.emptyPatch())),
                Arguments.of(new WorkoutTaskState.Extraction(WorkoutTaskState.Action.CONTINUE,null,null)),
                Arguments.of(new WorkoutTaskState.Extraction(WorkoutTaskState.Action.CONTINUE,"多余依据",WorkoutTaskState.emptyPatch())),
                Arguments.of(new WorkoutTaskState.Extraction(WorkoutTaskState.Action.RESTART,null,WorkoutTaskState.emptyPatch())),
                Arguments.of(new WorkoutTaskState.Extraction(WorkoutTaskState.Action.RESTART,"不存在的重开原文",WorkoutTaskState.emptyPatch())),
                Arguments.of(new WorkoutTaskState.Extraction(WorkoutTaskState.Action.CONTINUE,null,patch(Map.of(Field.GOAL,"UNKNOWN")))),
                Arguments.of(new WorkoutTaskState.Extraction(WorkoutTaskState.Action.CONTINUE,null,patch(Map.of(Field.GOAL,"FAT_LOSS"),Field.GOAL))));
    }
    @Test void legacyHistoryDoesNotAutomaticallyBecomeNewTaskFacts() {
        gateway.output = new WorkoutTaskState.Extraction(WorkoutTaskState.Action.CONTINUE,null,WorkoutTaskState.emptyPatch());
        var turn = resolver.resolveTask("继续",List.of(new AgentChatMessage(AgentMessageRole.USER,"旧话题减脂每次30分钟")),profile(),context(null));
        assertEquals(WorkoutTaskState.emptyPatch(),turn.update().next().explicit());
    }
    @Test void rejectsCrossUserHealthContextBeforeModelCall() {
        assertThrows(IllegalArgumentException.class, () -> resolver.resolveTask("继续",List.of(),profile(USER+1,DATE),context(null)));
        assertEquals(0,gateway.calls);
    }
    private static class Gateway implements AgentModelGateway {
        Object output; int calls;
        @Override public Flux<AgentModelChunk> stream(AgentPrompt prompt) { throw new AssertionError("unexpected streaming"); }
        @Override public <T> T generateStructured(AgentPrompt prompt, Class<T> type) {
            assertEquals(WorkoutTaskState.Extraction.class,type);
            calls++;
            return type.cast(output);
        }
    }
}
