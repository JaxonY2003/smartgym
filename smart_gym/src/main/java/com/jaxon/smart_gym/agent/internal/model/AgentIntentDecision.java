package com.jaxon.smart_gym.agent.internal.model;

import com.jaxon.smart_gym.agent.internal.domain.AgentIntent;
import com.jaxon.smart_gym.agent.internal.domain.QaContextRequirement;

import io.swagger.v3.oas.annotations.media.Schema;

public record AgentIntentDecision(
                @Schema(nullable = true) AgentIntent intent,

                Boolean needsClarification,

                @Schema(nullable = true) String clarificationQuestion,

                @Schema(nullable = true, description = """
                                仅 FITNESS_QA 使用。
                                NONE 表示不需要额外读取用户数据；
                                USER_DATA 表示需要读取用户保存的数据。
                                RECENT_WORKOUTS：需要查询近期已完成训练；
                                USER_DATA_AND_RECENT_WORKOUTS：
                                同时需要健康档案和近期训练。
                                其他意图或需要澄清时必须为 null。
                                """) QaContextRequirement qaContextRequirement,
                @Schema(nullable = true, description = """
                                                     仅 AVOID_EXERCISE 使用。保留用户提到的单个动作名称。
                                没有明确名称或指定了多个动作时为 null。
                                """) String exerciseName) {

        // 在 record 的类体里增加兼容构造器
        public AgentIntentDecision(
                        AgentIntent intent,
                        Boolean needsClarification,
                        String clarificationQuestion,
                        QaContextRequirement qaContextRequirement) {
                this(intent, needsClarification, clarificationQuestion, qaContextRequirement, null);

        }
}
