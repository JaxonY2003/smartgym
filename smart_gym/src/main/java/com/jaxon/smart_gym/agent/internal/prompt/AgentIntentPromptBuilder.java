package com.jaxon.smart_gym.agent.internal.prompt;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import com.jaxon.smart_gym.agent.internal.domain.AgentMessageRole;
import com.jaxon.smart_gym.agent.internal.model.AgentChatMessage;
import com.jaxon.smart_gym.agent.internal.model.AgentIntentPromptVersion;
import com.jaxon.smart_gym.agent.internal.model.AgentPrompt;
import com.jaxon.smart_gym.agent.internal.model.WorkoutTaskState;

import tools.jackson.databind.json.JsonMapper;

@Component
public class AgentIntentPromptBuilder {

  private final JsonMapper jsonMapper;

  public AgentIntentPromptBuilder(JsonMapper jsonMapper) {
    this.jsonMapper = jsonMapper;
  }

  private static final String TASK_SECTION = "{{WORKOUT_TASK_SECTION}}";
  private static final String TASK_DATA = "{{WORKOUT_TASK_DATA}}";

  public AgentPrompt build(
      String userMessage,
      List<AgentChatMessage> history,
      WorkoutTaskState taskState,
      AgentIntentPromptVersion version) {

    if (userMessage == null || userMessage.isBlank()) {
      throw new IllegalArgumentException("userMessage 不能为空");
    }

    String template = readTemplate(version);
    int sectionStart = template.indexOf(TASK_SECTION);
    int dataStart = template.indexOf(TASK_DATA);
    if (sectionStart < 0 || dataStart < sectionStart + TASK_SECTION.length()) {
      throw new IllegalStateException("Invalid intent classifier template: " + version.version());
    }

    String systemPrompt = template.substring(0, sectionStart);
    if (taskState != null) {
      systemPrompt += template.substring(sectionStart + TASK_SECTION.length(), dataStart)
          + jsonMapper.writeValueAsString(taskState.promptHint())
          + template.substring(dataStart + TASK_DATA.length());
    }

    return new AgentPrompt(
        systemPrompt,
        userMessage,
        normalizeHistory(history),
        null);
  }

  private String readTemplate(AgentIntentPromptVersion version) {
    if (!version.version().matches("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")) {
      throw new IllegalStateException("Invalid intent classifier version: " + version.version());
    }
    var resource = new ClassPathResource("prompts/intent-classifier/" + version.version() + ".txt");
    try (var stream = resource.getInputStream()) {
      byte[] content = stream.readAllBytes();
      String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
      if (!hash.equals(version.contentSha256())) {
        throw new IllegalStateException("Intent classifier template checksum mismatch: " + version.version());
      }
      return new String(content, StandardCharsets.UTF_8);
    } catch (IOException | NoSuchAlgorithmException e) {
      throw new IllegalStateException("Cannot load intent classifier version: " + version.version(), e);
    }
  }

  private List<AgentChatMessage> normalizeHistory(
      List<AgentChatMessage> history) {

    if (history == null || history.isEmpty()) {
      return List.of();
    }

    return history.stream()
        .filter(message -> message != null)
        .filter(message -> message.role() == AgentMessageRole.USER
            || message.role() == AgentMessageRole.ASSISTANT)
        .filter(message -> message.content() != null
            && !message.content().isBlank())
        .toList();
  }

}
