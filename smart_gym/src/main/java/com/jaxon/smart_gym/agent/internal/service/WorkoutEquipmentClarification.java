package com.jaxon.smart_gym.agent.internal.service;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.jaxon.smart_gym.agent.internal.domain.AgentMessageRole;
import com.jaxon.smart_gym.agent.internal.model.AgentChatMessage;
import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementPatch.EquipmentPreference;

/**
 * 只承接服务端上一轮明确的器械单项追问。
 * 精确匹配整句回答，不从任意文本中的“都可以”推断授权，也不覆盖附加限制。
 */
final class WorkoutEquipmentClarification {

    static final String PREFIX = "为了继续制定计划，请补充或确认：\n";
    static final String RANGE_QUESTION =
            "本次是否只做徒手？若接受徒手与已保存器械组合，回复“都可以”即可。"
            + "如果有“只用哑铃”等额外限制，目前还不能直接按这项限制自动编排，"
            + "请先调整器械配置或明确选择前两种范围。";
    static final String MISSING_CONFIGURATION_QUESTION =
            "目前还没有保存器械配置。回复“只做徒手”或“都可以”，我会先按徒手安排；"
            + "如果希望使用器械，请先在器械配置中填写器械和数量。";
    static final String PROFILE_REQUIRED_QUESTION =
            "你希望使用器械，但目前还没有保存器械配置。请先在器械配置中填写器械和数量；"
            + "也可以回复“只做徒手”或“都可以”，先按徒手安排。";

    // 保留识别旧版本已经持久化的提问，使现有会话也能继续。
    private static final Set<String> SINGLE_QUESTIONS = Set.of(
            "请明确本次只做徒手训练，还是使用已保存的器械配置。",
            "当前还没有器械配置，请先补充配置，或明确本次只做徒手训练。",
            RANGE_QUESTION, MISSING_CONFIGURATION_QUESTION, PROFILE_REQUIRED_QUESTION);

    private static final Set<String> FLEXIBLE_REPLIES = Set.of(
            "都可以", "都行", "均可", "两种都可以", "两种都行", "两种都接受",
            "徒手和器械都可以", "徒手和器械都行", "徒手器械都可以",
            "徒手和器械可以结合", "可以结合",
            "可以徒手也可以使用器械可以结合", "徒手也可以器械也可以",
            "有什么用什么", "你安排", "由你安排", "你来安排", "没有偏好");
    private static final Set<String> BODYWEIGHT_REPLIES = Set.of(
            "徒手", "徒手训练", "只做徒手", "只做徒手训练", "本次只做徒手",
            "本次只做徒手训练", "仅徒手", "仅徒手训练", "只用自重", "只做自重训练");
    private static final Set<String> PROFILE_REPLIES = Set.of(
            "使用已保存的器械配置", "使用已保存器械配置", "按已保存的器械配置",
            "按已保存器械配置", "使用我的器械配置", "按我的器械配置");

    private WorkoutEquipmentClarification() {
    }

    static Optional<EquipmentPreference> resolveReply(
            String userMessage, List<AgentChatMessage> history) {
        if (userMessage == null || !awaitingSingleEquipmentReply(history)) {
            return Optional.empty();
        }
        // 只忽略空格和陈述句标点，保留引号、问号以及额外文字，避免误改语义。
        String reply = userMessage.replaceAll("[\\s\\p{Zs}，,。！!；;、]", "");
        if (FLEXIBLE_REPLIES.contains(reply)) {
            return Optional.of(EquipmentPreference.ANY_AVAILABLE);
        }
        if (BODYWEIGHT_REPLIES.contains(reply)) {
            return Optional.of(EquipmentPreference.BODYWEIGHT_ONLY);
        }
        if (PROFILE_REPLIES.contains(reply)) {
            return Optional.of(EquipmentPreference.PROFILE);
        }
        return Optional.empty();
    }

    private static boolean awaitingSingleEquipmentReply(List<AgentChatMessage> history) {
        if (history == null) {
            return false;
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            AgentChatMessage message = history.get(i);
            if (message == null || message.content() == null || message.content().isBlank()
                    || (message.role() != AgentMessageRole.USER
                            && message.role() != AgentMessageRole.ASSISTANT)) {
                continue;
            }
            if (message.role() != AgentMessageRole.ASSISTANT) {
                return false;
            }
            String content = message.content().strip();
            return SINGLE_QUESTIONS.stream().anyMatch(question -> content.equals(PREFIX + question));
        }
        return false;
    }
}
