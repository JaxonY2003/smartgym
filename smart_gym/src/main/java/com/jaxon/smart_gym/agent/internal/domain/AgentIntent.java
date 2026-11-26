package com.jaxon.smart_gym.agent.internal.domain;

public enum AgentIntent {

    /**
     * 普通健身、训练、饮食知识问答。
     */
    FITNESS_QA,

    /**
     * 生成或调整训练计划
     */
    WORKOUT_PLAN,

    /**
     * 生成或调整饮食计划
     */
    MEAL_PLAN,

    /**
     * 同时生成训练计划和饮食计划。
     */
    WORKOUT_AND_MEAL_PLAN,

    /**
     * 记录用户的饮食。
     */
    MEAL_RECORD,
    
    /** 请求在之后的训练计划中长期避开某个动作。 */
    AVOID_EXERCISE

}
