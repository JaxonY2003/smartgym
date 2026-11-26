package com.jaxon.smart_gym.agent.evaluation;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;

import com.jaxon.smart_gym.agent.internal.domain.AgentIntent;
import com.jaxon.smart_gym.agent.internal.domain.AgentMessageRole;
import com.jaxon.smart_gym.agent.internal.domain.QaContextRequirement;
import com.jaxon.smart_gym.agent.internal.model.AgentChatMessage;
import com.jaxon.smart_gym.agent.internal.model.AgentIntentDecision;
import com.jaxon.smart_gym.agent.internal.model.AgentIntentPromptVersion;
import com.jaxon.smart_gym.agent.internal.service.AgentIntentClassifier;
import com.jaxon.smart_gym.common.exception.BusinessException;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

final class IntentClassifierEvaluation {
    private static final String CASES_RESOURCE = "evaluation/intent-v1-cases.json";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    enum Outcome {
        PASS, CLASSIFICATION_MISMATCH, REVIEW_REQUIRED, INVALID_OUTPUT, TIMEOUT, MODEL_ERROR, NOT_RUN
    }

    record Expected(AgentIntent intent, boolean needsClarification, QaContextRequirement qaContextRequirement,
            String exerciseName, List<List<String>> questionTermGroups) {
        String category() {
            if (needsClarification) {
                return "CLARIFICATION";
            }
            return intent == AgentIntent.FITNESS_QA ? "FITNESS_QA/" + qaContextRequirement : intent.name();
        }
    }

    record Sample(String id, String message, List<AgentChatMessage> history, Expected expected) {
        Sample {
            history = history == null ? List.of() : List.copyOf(history);
        }
    }

    record Dataset(String sha256, List<Sample> samples) {
    }

    record Configuration(String mode, String endpointHost, String model, Double temperature) {
    }

    record Result(String id, String message, List<AgentChatMessage> history, Expected expected,
            AgentIntentDecision actual, Outcome outcome, List<String> mismatchedFields, String errorCode, long durationMs) {
    }

    record Report(Instant startedAt, Configuration configuration, String promptName, String promptVersion,
            String promptSha256, String datasetSha256, Map<Outcome, Long> counts,
            Map<String, Summary> byCategory, List<Result> results) {
    }

    /** Strict rate uses the entire sample count, including cases that need review or could not run. */
    record Summary(long samples, double strictPassRate, Map<Outcome, Long> counts) {
    }

    private final AgentIntentClassifier classifier;

    IntentClassifierEvaluation(AgentIntentClassifier classifier) {
        this.classifier = classifier;
    }

    static Dataset loadDataset() throws IOException, NoSuchAlgorithmException {
        byte[] bytes;
        try (var stream = new ClassPathResource(CASES_RESOURCE).getInputStream()) {
            bytes = stream.readAllBytes();
        }
        List<Sample> samples = JSON.readValue(bytes, new TypeReference<>() {});
        var ids = new HashSet<String>();
        if (samples.isEmpty()) {
            throw new IllegalArgumentException("Intent evaluation dataset is empty");
        }
        for (Sample sample : samples) {
            if (blank(sample.id()) || !ids.add(sample.id()) || blank(sample.message())
                    || sample.history().stream().anyMatch(message -> blank(message.content())
                            || (message.role() != AgentMessageRole.USER && message.role() != AgentMessageRole.ASSISTANT))) {
                throw new IllegalArgumentException("Invalid intent evaluation input: " + sample.id());
            }
            validateExpected(sample);
        }
        return new Dataset(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)), List.copyOf(samples));
    }

    private static void validateExpected(Sample sample) {
        Expected expected = sample.expected();
        boolean hasTerms = expected != null && expected.questionTermGroups() != null && !expected.questionTermGroups().isEmpty();
        if (expected == null
                || (expected.intent() == null) != expected.needsClarification()
                || (expected.intent() == AgentIntent.FITNESS_QA) != (expected.qaContextRequirement() != null)
                || (expected.intent() == AgentIntent.AVOID_EXERCISE) != (expected.exerciseName() != null)
                || (expected.exerciseName() != null && blank(expected.exerciseName()))
                || hasTerms != expected.needsClarification()
                || (hasTerms && expected.questionTermGroups().stream().anyMatch(group -> group == null
                        || group.isEmpty() || group.stream().anyMatch(IntentClassifierEvaluation::blank)))) {
            throw new IllegalArgumentException("Invalid intent evaluation label: " + sample.id());
        }
    }

    Report run(Dataset dataset, Configuration configuration, AgentIntentPromptVersion version) {
        Instant startedAt = Instant.now();
        var results = new ArrayList<Result>();
        var counts = new LinkedHashMap<Outcome, Long>();
        var byCategory = new LinkedHashMap<String, Map<Outcome, Long>>();
        for (Outcome outcome : Outcome.values()) {
            counts.put(outcome, 0L);
        }
        String stopCode = null;
        for (Sample sample : dataset.samples()) {
            Result result = stopCode == null ? evaluate(sample, version)
                    : new Result(sample.id(), sample.message(), sample.history(), sample.expected(), null,
                            Outcome.NOT_RUN, List.of(), stopCode, 0);
            results.add(result);
            counts.merge(result.outcome(), 1L, Long::sum);
            byCategory.computeIfAbsent(result.expected().category(), key -> new LinkedHashMap<>())
                    .merge(result.outcome(), 1L, Long::sum);
            if (result.outcome() == Outcome.MODEL_ERROR && ("MODEL_AUTH_FAILED".equals(result.errorCode())
                    || "MODEL_QUOTA_EXHAUSTED".equals(result.errorCode()) || "AGENT_INTERRUPTED".equals(result.errorCode()))) {
                stopCode = result.errorCode();
            }
        }
        var summaries = new LinkedHashMap<String, Summary>();
        byCategory.forEach((category, outcomes) -> {
            long total = outcomes.values().stream().mapToLong(Long::longValue).sum();
            double rate = (double) outcomes.getOrDefault(Outcome.PASS, 0L) / total;
            summaries.put(category, new Summary(total, rate, outcomes));
        });
        return new Report(startedAt, configuration, "intent-classifier", version.version(), version.contentSha256(),
                dataset.sha256(), counts, summaries, List.copyOf(results));
    }

    private Result evaluate(Sample sample, AgentIntentPromptVersion version) {
        Expected expected = sample.expected();
        AgentIntentDecision actual = null;
        var differences = new ArrayList<String>();
        Outcome outcome;
        String errorCode = null;
        long started = System.nanoTime();
        try {
            actual = classifier.classify(sample.message(), sample.history(), null, version);
            compare(differences, "intent", expected.intent(), actual.intent());
            compare(differences, "needsClarification", expected.needsClarification(), actual.needsClarification());
            compare(differences, "qaContextRequirement", expected.qaContextRequirement(), actual.qaContextRequirement());
            compare(differences, "exerciseName", normalize(expected.exerciseName()), normalize(actual.exerciseName()));
            if (!differences.isEmpty()) {
                outcome = Outcome.CLASSIFICATION_MISMATCH;
            } else if (expected.needsClarification() && !matchesQuestion(expected, actual.clarificationQuestion())) {
                differences.add("clarificationQuestion");
                outcome = Outcome.REVIEW_REQUIRED;
            } else {
                outcome = Outcome.PASS;
            }
        } catch (BusinessException error) {
            errorCode = error.getCode();
            if ("AGENT_OUTPUT_INVALID".equals(errorCode)) {
                outcome = Outcome.INVALID_OUTPUT;
            } else if (error.getStatus() == HttpStatus.GATEWAY_TIMEOUT || "MODEL_TIMEOUT".equals(errorCode)) {
                outcome = Outcome.TIMEOUT;
            } else {
                outcome = Outcome.MODEL_ERROR;
            }
        }
        return new Result(sample.id(), sample.message(), sample.history(), expected, actual, outcome,
                List.copyOf(differences), errorCode, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
    }

    static void write(Report report, Path output) throws IOException {
        Files.createDirectories(output.toAbsolutePath().getParent());
        JSON.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), report);
    }

    private static boolean matchesQuestion(Expected expected, String actual) {
        String question = normalize(actual);
        return expected.questionTermGroups().stream()
                .allMatch(group -> group.stream().map(IntentClassifierEvaluation::normalize).anyMatch(question::contains));
    }

    private static void compare(List<String> differences, String field, Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) {
            differences.add(field);
        }
    }

    private static String normalize(String value) {
        return value == null ? null : value.replaceAll("(?U)\\s+", "");
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
