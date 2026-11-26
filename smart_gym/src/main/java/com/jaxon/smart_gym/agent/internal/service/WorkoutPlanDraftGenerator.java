package com.jaxon.smart_gym.agent.internal.service;

import java.util.List;

import org.springframework.stereotype.Service;

import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;
import com.jaxon.smart_gym.agent.internal.gateway.AgentModelGateway;
import com.jaxon.smart_gym.agent.internal.model.AgentChatMessage;
import com.jaxon.smart_gym.agent.internal.model.AgentPrompt;
import com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseCandidate;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanDraft;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements;
import com.jaxon.smart_gym.agent.internal.prompt.WorkoutPlanPromptBuilder;

@Service
public class WorkoutPlanDraftGenerator {

    private final WorkoutPlanPromptBuilder promptBuilder;
    private final AgentModelGateway modelGateway;
    private final WorkoutPlanDraftValidator draftValidator;

    public WorkoutPlanDraftGenerator(
            WorkoutPlanPromptBuilder promptBuilder,
            AgentModelGateway modelGateway,
            WorkoutPlanDraftValidator draftValidator) {

        this.promptBuilder = promptBuilder;
        this.modelGateway = modelGateway;
        this.draftValidator = draftValidator;
    }

    /**
     * 根据已确定的需求和真实动作候选生成训练计划草稿。
     *
     * 调用前：
     * 1. 需求解析结果必须为 ready。
     * 2. 候选加载结果必须为 READY。
     *
     * 返回：
     * 已通过结构和本次业务条件校验的草稿。
     *
     * 本方法不保存草稿，不修改 Run，不执行计划写入。
     */
    public WorkoutPlanDraft generate(
            String userMessage,
            List<AgentChatMessage> history,
            HealthCoachContext context,
            WorkoutPlanRequirements requirements,
            List<WorkoutExerciseCandidate> candidates) {

        // 1. 模型调用前检查服务端准备的输入。
        draftValidator.validateGenerationInputs(requirements, candidates);

        /*
         * 2. 固定本次候选快照。
         *
         * Prompt 和结果校验必须使用同一份候选，
         * 生成过程中不重新查询动作库。
         */
        List<WorkoutExerciseCandidate> candidateSnapshot = List.copyOf(candidates);

        // 3. 构造训练计划专用 Prompt。
        AgentPrompt prompt = promptBuilder.build(userMessage, history, context, requirements, candidateSnapshot);

        // 4. 调用现有网关，获取结构化草稿。
        WorkoutPlanDraft draft = modelGateway.generateStructured(prompt, WorkoutPlanDraft.class);

        // 5. 验证结构、训练条件和动作候选范围。
        draftValidator.validate(
                draft,
                requirements,
                candidateSnapshot);

        // 6. 只返回通过校验的草稿。
        return draft;
    }

}
