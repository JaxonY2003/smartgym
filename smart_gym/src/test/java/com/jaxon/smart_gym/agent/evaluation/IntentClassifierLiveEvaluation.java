package com.jaxon.smart_gym.agent.evaluation;

import static com.jaxon.smart_gym.agent.internal.prompt.IntentPromptTestVersions.V1;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;

import com.jaxon.smart_gym.agent.evaluation.IntentClassifierEvaluation.Configuration;
import com.jaxon.smart_gym.agent.internal.gateway.SpringAiAgentModelGateway;
import com.jaxon.smart_gym.agent.internal.model.AgentIntentPromptVersion;
import com.jaxon.smart_gym.agent.internal.prompt.AgentIntentPromptBuilder;
import com.jaxon.smart_gym.agent.internal.service.AgentIntentClassifier;

import tools.jackson.databind.json.JsonMapper;

/** Manual evaluation using only the bundled synthetic dataset. */
@EnabledIfSystemProperty(named = "intent.eval.live", matches = "true")
class IntentClassifierLiveEvaluation {
    @Test
    void evaluatePublishedPrompt() throws Exception {
        URI endpoint = URI.create(requiredProperty("intent.eval.baseUrl"));
        if (!"https".equalsIgnoreCase(endpoint.getScheme()) || endpoint.getHost() == null
                || endpoint.getUserInfo() != null || endpoint.getQuery() != null || endpoint.getFragment() != null) {
            throw new IllegalArgumentException("intent.eval.baseUrl must be an HTTPS model endpoint without embedded credentials");
        }
        String model = requiredProperty("intent.eval.model");
        double temperature = Double.parseDouble(requiredProperty("intent.eval.temperature"));
        String key = System.getenv("INTENT_EVAL_API_KEY");
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("Set INTENT_EVAL_API_KEY in the process environment");
        }
        String versionName = System.getProperty("intent.eval.version", V1.version());
        String hash = V1.version().equals(versionName) ? V1.contentSha256() : requiredProperty("intent.eval.promptSha256");
        var version = new AgentIntentPromptVersion(null, versionName, hash);
        var builder = new AgentIntentPromptBuilder(JsonMapper.builder().build());
        builder.build("检查评测模板", java.util.List.of(), null, version);
        var options = OpenAiChatOptions.builder().apiKey(key).baseUrl(endpoint.toString()).model(model)
                .temperature(temperature).timeout(Duration.ofSeconds(45)).maxRetries(0).build();
        var chatModel = OpenAiChatModel.builder().options(options).build();
        var gateway = new SpringAiAgentModelGateway(ChatClient.builder(chatModel).build());
        var classifier = new AgentIntentClassifier(builder, gateway);
        var evaluation = new IntentClassifierEvaluation(classifier);
        var report = evaluation.run(IntentClassifierEvaluation.loadDataset(),
                new Configuration("live", endpoint.getHost(), model, temperature), version);
        Path output = Path.of(System.getProperty("intent.eval.report", "target/intent-evaluation/" + versionName + "-live.json"));
        IntentClassifierEvaluation.write(report, output);
        System.out.println("Intent evaluation " + report.counts() + " -> " + output);
    }

    private static String requiredProperty(String name) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing system property: " + name);
        }
        return value;
    }
}
