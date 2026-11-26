package com.jaxon.smart_gym.agent.evaluation;

import static com.jaxon.smart_gym.agent.evaluation.IntentClassifierEvaluation.Outcome.*;
import static com.jaxon.smart_gym.agent.internal.prompt.IntentPromptTestVersions.V1;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.http.HttpStatus;

import com.jaxon.smart_gym.agent.evaluation.IntentClassifierEvaluation.Configuration;
import com.jaxon.smart_gym.agent.evaluation.IntentClassifierEvaluation.Dataset;
import com.jaxon.smart_gym.agent.internal.domain.AgentIntent;
import com.jaxon.smart_gym.agent.internal.domain.QaContextRequirement;
import com.jaxon.smart_gym.agent.internal.gateway.AgentModelGateway;
import com.jaxon.smart_gym.agent.internal.gateway.SpringAiAgentModelGateway;
import com.jaxon.smart_gym.agent.internal.model.AgentIntentDecision;
import com.jaxon.smart_gym.agent.internal.model.AgentPrompt;
import com.jaxon.smart_gym.agent.internal.prompt.AgentIntentPromptBuilder;
import com.jaxon.smart_gym.agent.internal.service.AgentIntentClassifier;
import com.jaxon.smart_gym.agent.internal.support.QaToolTestModel;
import com.jaxon.smart_gym.common.exception.BusinessException;

import reactor.core.publisher.Flux;
import tools.jackson.databind.json.JsonMapper;

class IntentClassifierEvaluationTests {
    private final JsonMapper json = JsonMapper.builder().build();
    private final AgentModelGateway gateway = mock(AgentModelGateway.class);
    private final IntentClassifierEvaluation evaluation = new IntentClassifierEvaluation(
            new AgentIntentClassifier(new AgentIntentPromptBuilder(json), gateway));
    private final Configuration config = new Configuration("mock", null, "synthetic-test-double", null);

    @Test
    void runsAllCasesThroughTheClassifierAndWritesAReproducibleFixtureReport() throws Exception {
        var dataset = IntentClassifierEvaluation.loadDataset();
        var categories = dataset.samples().stream().map(sample -> sample.expected().intent()).filter(Objects::nonNull)
                .collect(Collectors.toCollection(() -> EnumSet.noneOf(AgentIntent.class)));
        assertEquals(EnumSet.allOf(AgentIntent.class), categories);
        var contexts = dataset.samples().stream().map(sample -> sample.expected().qaContextRequirement())
                .filter(Objects::nonNull).collect(Collectors.toSet());
        assertEquals(EnumSet.allOf(QaContextRequirement.class), contexts);
        assertTrue(dataset.samples().stream().anyMatch(sample -> sample.expected().needsClarification()));

        var samples = dataset.samples().stream().collect(Collectors.toMap(
                sample -> Map.entry(sample.message(), sample.history()), sample -> sample));
        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class))).thenAnswer(invocation -> {
            AgentPrompt prompt = invocation.getArgument(0);
            var sample = samples.get(Map.entry(prompt.userMessage(), prompt.history()));
            assertNotNull(sample, "The current message and history should arrive together");
            assertTrue(prompt.systemPrompt().contains("SmartGym Copilot 的用户意图分类器"));
            assertNull(prompt.context());
            var label = sample.expected();
            String question = label.needsClarification() ? "请问" + label.questionTermGroups().stream()
                    .map(List::getFirst).collect(Collectors.joining("，")) + "？" : null;
            return new AgentIntentDecision(label.intent(), label.needsClarification(), question,
                    label.qaContextRequirement(), label.exerciseName());
        });
        var report = evaluation.run(dataset, config, V1);
        assertEquals(30, dataset.samples().size());
        assertEquals(30L, report.counts().get(PASS));
        verify(gateway, times(30)).generateStructured(any(), eq(AgentIntentDecision.class));
        Path output = Path.of("target/intent-evaluation/v1-mock.json");
        IntentClassifierEvaluation.write(report, output);
        var saved = json.readTree(output.toFile());
        assertEquals("mock", saved.path("configuration").path("mode").asText());
        assertEquals(dataset.sha256(), saved.path("datasetSha256").asText());
        assertEquals(V1.contentSha256(), saved.path("promptSha256").asText());
        assertEquals(30, saved.path("results").size());
    }

    @Test
    void sendsSyntheticHistoryUsingTheProductionGatewayAndParsesItsOutput() throws Exception {
        var chatModel = new QaToolTestModel();
        String output = """
                {"intent":"AVOID_EXERCISE","needsClarification":false,"clarificationQuestion":null,
                "qaContextRequirement":null,"exerciseName":"壶铃摆动"}
                """;
        chatModel.handler = prompt -> Flux.just(QaToolTestModel.text(output));
        var dataset = IntentClassifierEvaluation.loadDataset();
        var sample = dataset.samples().stream().filter(item -> item.id().equals("avoid-resolved-reference"))
                .findFirst().orElseThrow();
        var gateway = new SpringAiAgentModelGateway(ChatClient.builder(chatModel).build());
        var evaluation = new IntentClassifierEvaluation(new AgentIntentClassifier(new AgentIntentPromptBuilder(json), gateway));

        var report = evaluation.run(new Dataset(dataset.sha256(), List.of(sample)), config, V1);

        assertEquals(PASS, report.results().getFirst().outcome());
        assertEquals(1, chatModel.prompts.size());
        var messages = chatModel.prompts.getFirst().getInstructions();
        assertEquals(4, messages.size());
        assertTrue(messages.getFirst().getText().contains("SmartGym Copilot 的用户意图分类器"));
        assertTrue(messages.getFirst().getText().contains("exerciseName"));
        assertEquals(sample.history().get(0).content(), messages.get(1).getText());
        assertEquals(sample.history().get(1).content(), messages.get(2).getText());
        assertEquals(sample.message(), messages.getLast().getText());
    }

    @Test
    void separatesMisclassificationAmbiguousWordingErrorsAndUnattemptedCases() throws Exception {
        var dataset = IntentClassifierEvaluation.loadDataset();
        var ids = List.of("workout-today-only", "clarify-avoid-unresolved", "qa-exercise", "qa-saved-training",
                "meal-future", "record-explicit");
        var selected = new Dataset(dataset.sha256(), ids.stream().map(id -> dataset.samples().stream()
                .filter(sample -> sample.id().equals(id)).findFirst().orElseThrow()).toList());
        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class)))
                .thenReturn(new AgentIntentDecision(AgentIntent.AVOID_EXERCISE, false, null, null, "保加利亚分腿蹲"))
                .thenReturn(new AgentIntentDecision(null, true, "能多说一点吗？", null, null))
                .thenReturn(new AgentIntentDecision(AgentIntent.FITNESS_QA, false, null, null))
                .thenThrow(new BusinessException("MODEL_UNAVAILABLE", "超时", HttpStatus.GATEWAY_TIMEOUT))
                .thenThrow(new BusinessException("MODEL_AUTH_FAILED", "认证失败", HttpStatus.BAD_GATEWAY));
        var report = evaluation.run(selected, config, V1);
        var expectedOutcomes = List.of(CLASSIFICATION_MISMATCH, REVIEW_REQUIRED, INVALID_OUTPUT, TIMEOUT, MODEL_ERROR, NOT_RUN);
        IntStream.range(0, ids.size()).forEach(i -> {
            assertEquals(ids.get(i), report.results().get(i).id());
            assertEquals(expectedOutcomes.get(i), report.results().get(i).outcome());
        });
        assertEquals(List.of("intent", "exerciseName"), report.results().getFirst().mismatchedFields());
        assertEquals("MODEL_AUTH_FAILED", report.results().getLast().errorCode());
        verify(gateway, times(5)).generateStructured(any(), eq(AgentIntentDecision.class));
    }
}
