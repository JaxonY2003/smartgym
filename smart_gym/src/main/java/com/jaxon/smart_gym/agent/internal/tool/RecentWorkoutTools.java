package com.jaxon.smart_gym.agent.internal.tool;

import java.util.Objects;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

@Component
public class RecentWorkoutTools {
        public static final String TOOL_NAME = AgentToolCatalog.RECENT_WORKOUTS;

        private final RecentWorkoutToolExecutor executor;

        public RecentWorkoutTools(
                        RecentWorkoutToolExecutor executor) {

                this.executor = Objects.requireNonNull(
                                executor,
                                "executor must not be null");
        }

        @Tool(name = TOOL_NAME, description = """
                        查询当前用户近期已完成的训练记录。
                        适用于回答近期完成训练次数、训练时长和训练量相关问题。
                        查询基准日期及当前用户身份由服务端确定，日期区间按 UTC 计算。
                        返回查询区间、区间内记录总数、实际返回数量、是否截断及训练摘要。
                        回答时应根据 total、returnedCount 和 truncated 区分总记录与已返回记录。
                        """, returnDirect = false)
        public RecentWorkoutQueryService.Result getRecentCompletedWorkouts(
                        @ToolParam(required = false, description = """
                                        查询天数，包含服务端基准日期当天。
                                        省略时默认 7 天，取值范围为 1 到 30。
                                        """) Integer lookbackDays,

                        @ToolParam(required = false, description = """
                                        最多返回的训练记录数量。
                                        省略时默认 5 条，取值范围为 1 到 10。
                                        """) Integer limit,
                        ToolContext toolContext) {

                var executionContext = AgentToolContextSupport.requireExecution(toolContext);

                var events = AgentToolContextSupport.events(toolContext);

                return executor.query(
                                executionContext,
                                lookbackDays,
                                limit,
                                events);

        }
}
