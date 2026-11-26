package com.jaxon.smart_gym.agent.internal.tool;

import java.util.Objects;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

import com.jaxon.smart_gym.agent.internal.context.FitnessProfileSnapshot;

@Component
public class FitnessProfileTools {

    public static final String TOOL_NAME = AgentToolCatalog.FITNESS_PROFILE;

    private final FitnessProfileToolExecutor executor;

    public FitnessProfileTools(
            FitnessProfileToolExecutor executor) {

        this.executor = Objects.requireNonNull(
                executor,
                "executor must not be null");
    }

    @Tool(name = TOOL_NAME, returnDirect = false, description = """
            查询当前用户保存的健身档案与训练目标。
            返回基础档案是否存在、年龄、身高、体重及其来源、
            训练经验、每周训练天数、单次训练时长、
            训练目标、有效健康限制及可用器械。

            适用于需要读取用户已保存个人资料的问题。
            本工具不查询近期训练记录和完成次数。

            用户身份和计算基准日期由服务端提供，无需传参。
            referenceDate 用于年龄和限制有效期计算，
            不表示该日期的历史档案版本。
            档案和身体指标读取查询时数据库中的可用数据。

            profileAvailable=false 只表示基础档案不存在。
            null 或空列表不能被解释为用户没有健康风险。
            器械应结合 equipmentConfigured 判断。
            """)
    public FitnessProfileSnapshot getMyFitnessProfile(
            ToolContext toolContext) {

        var executionContext = AgentToolContextSupport.requireExecution(
                toolContext);

        var events = AgentToolContextSupport.events(
                toolContext);

        return executor.query(
                executionContext,
                events);
    }

}
