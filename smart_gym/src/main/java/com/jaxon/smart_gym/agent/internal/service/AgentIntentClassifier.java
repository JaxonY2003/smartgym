package com.jaxon.smart_gym.agent.internal.service;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.jaxon.smart_gym.agent.internal.domain.AgentIntent;
import com.jaxon.smart_gym.agent.internal.gateway.AgentModelGateway;
import com.jaxon.smart_gym.agent.internal.model.AgentChatMessage;
import com.jaxon.smart_gym.agent.internal.model.AgentIntentDecision;
import com.jaxon.smart_gym.agent.internal.model.AgentIntentPromptVersion;
import com.jaxon.smart_gym.agent.internal.model.AgentPrompt;
import com.jaxon.smart_gym.agent.internal.model.WorkoutTaskState;
import com.jaxon.smart_gym.agent.internal.prompt.AgentIntentPromptBuilder;
import com.jaxon.smart_gym.common.exception.BusinessException;

@Service
public class AgentIntentClassifier {

    private final AgentIntentPromptBuilder promptBuilder;
    private final AgentModelGateway modelGateway;

    public AgentIntentClassifier(
            AgentIntentPromptBuilder promptBuilder,
            AgentModelGateway modelGateway) {

        this.promptBuilder = promptBuilder;
        this.modelGateway = modelGateway;
    }

    public AgentIntentDecision classify(
            String userMessage,
            List<AgentChatMessage> history,
            WorkoutTaskState taskState,
            AgentIntentPromptVersion version) {

        AgentPrompt prompt = promptBuilder.build(
                userMessage,
                history,
                taskState,
                version);

        AgentIntentDecision decision = modelGateway.generateStructured(
                prompt,
                AgentIntentDecision.class);

        validateDecision(decision);

        return decision;
    }

    private void validateDecision(
            AgentIntentDecision decision) {

        // 结果对象和是否需要澄清的标记都必须存在。
        if (decision == null
                || decision.needsClarification() == null) {

            throw invalidDecision();
        }

        String exerciseName = decision.exerciseName();

        if (exerciseName != null && (decision.intent() != AgentIntent.AVOID_EXERCISE
                || decision.needsClarification()
                || exerciseName.isBlank()
                || exerciseName.strip().length() > 128)) {
            throw invalidDecision();
        }

        // 分支一：需要澄清。
        if (decision.needsClarification()) {

            // 此时不应指定意图，而且必须提供非空白的问题。
            if (decision.intent() != null
                    || decision.clarificationQuestion() == null
                    || decision.clarificationQuestion().isBlank()
                    || decision.qaContextRequirement() != null) {

                throw invalidDecision();
            }

            return;
        }

        // 分支二：意图已经明确。
        // 此时必须指定意图，而且澄清问题必须为 null。
        if (decision.intent() == null
                || decision.clarificationQuestion() != null) {

            throw invalidDecision();
        }

        /*
         * FITNESS_QA 必须明确是否需要用户数据。
         *
         * 缺失字段属于非法模型输出，
         * 不能将 null 静默解释成 NONE。
         */
        if (decision.intent() == AgentIntent.FITNESS_QA) {

            if (decision.qaContextRequirement() == null) {
                throw invalidDecision();
            }

            return;
        }

        /*
         * 其他意图的数据加载由后端固定流程决定，
         * 不使用这个问答专用字段。
         */
        if (decision.qaContextRequirement() != null) {
            throw invalidDecision();
        }

    }

    private BusinessException invalidDecision() {

        return new BusinessException(
                "AGENT_OUTPUT_INVALID",
                "模型返回的意图分类结果不合法，请稍后重试",
                HttpStatus.BAD_GATEWAY);
    }
}